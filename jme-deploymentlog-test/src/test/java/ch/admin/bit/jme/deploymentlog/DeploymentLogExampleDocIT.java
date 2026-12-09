package ch.admin.bit.jme.deploymentlog;

import ch.admin.bit.jeap.jme.test.BootServiceSpringIntegrationTestBase;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static ch.admin.bit.jme.deploymentlog.DeploymentLogExampleIT.AUTH_BASE_URL;
import static ch.admin.bit.jme.deploymentlog.DeploymentLogExampleIT.SERVICE_BASE_URL;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The docs API, read as the jEAP Doc Service reads it: with a bearer token of the OAuth mock server carrying
 * {@code jme_@deployment-documentation_#read}.
 */
@Slf4j
class DeploymentLogExampleDocIT extends BootServiceSpringIntegrationTestBase {

    private static final String DOC_CLIENT = "jme-deploymentlog-doc-client";
    private static final String NO_ROLE_CLIENT = "jme-deploymentlog-no-role-client";
    private static final String CLIENT_SECRET = "secret";
    private static final String DAY = "2025-01-05";

    // Set per test: the test base shares one instance across the tests of the class
    private String systemName;
    private String jiraProject;
    private String token;

    /**
     * A project key of letters only, unique per test: the database keeps the projects of earlier tests.
     */
    private static String uniqueJiraProject() {
        StringBuilder key = new StringBuilder("JMEDOC");
        UUID.randomUUID().toString().replace("-", "").chars().limit(8)
                .forEach(hexDigit -> key.append((char) ('A' + Character.digit(hexDigit, 16))));
        return key.toString();
    }

    @BeforeAll
    static void startServices() throws Exception {
        startService("jme-deploymentlog-auth-scs", AUTH_BASE_URL);
        // The indexes are refreshed in the background; every second here, so that the tests wait briefly
        startService("jme-deploymentlog-service", SERVICE_BASE_URL, Map.of(
                "jeap.deploymentlog.flow.enabled", "false",
                "jeap.deploymentlog.docs-api.index-refresh-interval", "PT1S",
                "jeap.deploymentlog.docs-api.index-refresh-initial-delay", "PT1S"));
    }

    @BeforeEach
    void prepare() {
        systemName = "JME-DOC-IT-" + UUID.randomUUID();
        jiraProject = uniqueJiraProject();
        token = fetchAccessToken(AUTH_BASE_URL, DOC_CLIENT, CLIENT_SECRET);
    }

    @Test
    void docsApi_withoutToken_isUnauthorized() {
        given()
                .baseUri(SERVICE_BASE_URL)
                .when()
                .get("/docs-api/systems")
                .then()
                .statusCode(HttpStatus.UNAUTHORIZED.value());
    }

    @Test
    void docsApi_withTheBasicCredentialsOfTheRestApi_isUnauthorized() {
        given()
                .baseUri(SERVICE_BASE_URL)
                .auth().preemptive().basic("read", "secret")
                .when()
                .get("/docs-api/systems")
                .then()
                .statusCode(HttpStatus.UNAUTHORIZED.value());
    }

    @Test
    void docsApi_withATokenWithoutTheRole_isForbidden() {
        String tokenWithoutRole = fetchAccessToken(AUTH_BASE_URL, NO_ROLE_CLIENT, CLIENT_SECRET);

        given()
                .baseUri(SERVICE_BASE_URL)
                .auth().oauth2(tokenWithoutRole)
                .when()
                .get("/docs-api/systems")
                .then()
                .statusCode(HttpStatus.FORBIDDEN.value());
    }

    @Test
    void environments_listsDevInStagingOrder() {
        // Environments are created lazily from a deployment's environmentName: register one of its own rather
        // than relying on another test method to have created DEV first.
        registerAndCompleteDeployment();

        JsonPath environments = read("/docs-api/environments").jsonPath();

        assertThat(environments.getList("environments.name", String.class)).contains("DEV");
    }

    @Test
    void deployment_isDeliveredInFull_andNotModifiedForItsEntityTag() {
        String deploymentId = registerAndCompleteDeployment();

        Response response = read("/docs-api/deployments/" + deploymentId);
        JsonPath deployment = response.jsonPath();
        String etag = response.header("ETag");

        assertThat(etag).matches("\"sha256:[0-9a-f]{64}\"").isEqualTo(headerOf(deployment.getString("etag")));
        assertThat(response.header("Cache-Control")).isEqualTo("no-cache");
        assertThat(deployment.getString("system")).isEqualTo(systemName);
        assertThat(deployment.getString("component")).isEqualTo("TestComponent");
        assertThat(deployment.getString("state")).isEqualTo("SUCCESS");
        assertThat(deployment.getString("version.name")).isEqualTo("1.2.70-5");
        assertThat(deployment.getString("changelog.jiraIssues[0].url"))
                .isEqualTo("https://jira.example.com/browse/" + jiraProject + "-1");

        given()
                .baseUri(SERVICE_BASE_URL)
                .auth().oauth2(token)
                .header("If-None-Match", etag)
                .when()
                .get("/docs-api/deployments/" + deploymentId)
                .then()
                .statusCode(HttpStatus.NOT_MODIFIED.value());
    }

    @Test
    void systemIndex_listsTheSystemWithTheEntityTagsOfItsResources() {
        registerAndCompleteDeployment();

        String entry = "systems.find { it.name == '%s' }".formatted(systemName);
        // The stored index can list the system before the deployment completed, with the tags of that state: the
        // next refresh, moments later, carries those of the completed deployment
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            JsonPath index = read("/docs-api/systems").jsonPath();
            String currentStateUrl = index.getString(entry + ".currentState.contentUrl");

            assertThat(currentStateUrl)
                    .isEqualTo("/jme-deploymentlog-service/docs-api/systems/" + systemName + "/current-state");
            Response currentState = readContentUrl(currentStateUrl);
            assertThat(currentState.header("ETag")).isEqualTo(headerOf(index.getString(entry + ".currentState.etag")));
            assertThat(currentState.jsonPath().getString("components[0].environments[0].version"))
                    .isEqualTo("1.2.70-5");

            Response versionFlows = readContentUrl(index.getString(entry + ".versionFlows.contentUrl"));
            assertThat(versionFlows.header("ETag")).isEqualTo(headerOf(index.getString(entry + ".versionFlows.etag")));
            assertThat(versionFlows.jsonPath().getString("components[0].name")).isEqualTo("TestComponent");
            // The service runs without the version history (jeap.deploymentlog.flow.enabled: false): no versions
            assertThat(versionFlows.jsonPath().getList("components[0].versions")).isEmpty();
        });
    }

    @Test
    void deploymentDay_containsTheDeployment_underTheEntityTagItsIndexEntryCarries() {
        String deploymentId = registerAndCompleteDeployment();

        String entry = "days.find { it.day == '%s' }".formatted(DAY);
        // The day's stored tag follows the write moments later, when the service has processed its queue
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            JsonPath index = read("/docs-api/deployment-days?from=" + DAY).jsonPath();
            Response day = readContentUrl(index.getString(entry + ".contentUrl"));
            assertThat(day.header("ETag")).isEqualTo(headerOf(index.getString(entry + ".etag")));
            assertThat(day.jsonPath().getList("deployments.externalId", String.class)).contains(deploymentId);
        });
    }

    @Test
    void jiraProjectIssues_deliverHowFarTheIssueGot() {
        String deploymentId = registerAndCompleteDeployment();

        String entry = "projects.find { it.key == '%s' }".formatted(jiraProject);
        // As for the systems index: a refresh before the deployment completed lists the project with an older tag
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            JsonPath index = read("/docs-api/jira-projects").jsonPath();
            Response issues = readContentUrl(index.getString(entry + ".contentUrl"));

            assertThat(issues.header("ETag")).isEqualTo(headerOf(index.getString(entry + ".etag")));
            JsonPath issue = issues.jsonPath();
            assertThat(issue.getString("issues[0].key")).isEqualTo(jiraProject + "-1");
            assertThat(issue.getString("issues[0].status.reached")).isEqualTo("DEV");
            assertThat(issue.getString("issues[0].latestDeployment.externalId")).isEqualTo(deploymentId);
        });
    }

    @Test
    void unknownSystem_isAProblemDocument() {
        given()
                .baseUri(SERVICE_BASE_URL)
                .auth().oauth2(token)
                .when()
                .get("/docs-api/systems/no-such-system/current-state")
                .then()
                .statusCode(HttpStatus.NOT_FOUND.value())
                .contentType("application/problem+json");
    }

    private Response read(String path) {
        return given()
                .baseUri(SERVICE_BASE_URL)
                .auth().oauth2(token)
                .when()
                .get(path)
                .then()
                .statusCode(HttpStatus.OK.value())
                .extract().response();
    }

    /**
     * A {@code contentUrl} is a path with the context path, resolved against the service's host.
     */
    private Response readContentUrl(String contentUrl) {
        return given()
                .baseUri("http://localhost:8080")
                .urlEncodingEnabled(false)
                .auth().oauth2(token)
                .when()
                .get(contentUrl)
                .then()
                .statusCode(HttpStatus.OK.value())
                .extract().response();
    }

    private String registerAndCompleteDeployment() {
        String deploymentId = UUID.randomUUID().toString();
        given()
                .baseUri(SERVICE_BASE_URL)
                .auth().preemptive().basic("write", "secret")
                .contentType(ContentType.JSON)
                .body("""
                        {
                            "startedAt": "%sT05:59:53.627Z",
                            "startedBy": "User1",
                            "environmentName": "DEV",
                            "deploymentTypes": ["CODE"],
                            "componentVersion": {
                                "versionName": "1.2.70-5",
                                "taggedAt": "2022-04-08T07:09:03.627Z",
                                "versionControlUrl": "string",
                                "commitRef": "string",
                                "commitedAt": "2022-02-08T07:09:03.627Z",
                                "publishedVersion": true,
                                "componentName": "TestComponent",
                                "systemName": "%s"
                            },
                            "deploymentUnit": {
                                "type": "DOCKER_IMAGE",
                                "coordinates": "string",
                                "artifactRepositoryUrl": "string"
                            },
                            "changelog": {
                                "comment": "Docs API example",
                                "jiraIssueKeys": ["%s-1"]
                            }
                        }
                        """.formatted(DAY, systemName, jiraProject))
                .when()
                .put("/api/deployment/" + deploymentId)
                .then()
                .statusCode(HttpStatus.CREATED.value());
        given()
                .baseUri(SERVICE_BASE_URL)
                .auth().preemptive().basic("write", "secret")
                .contentType(ContentType.JSON)
                .body("""
                        {"state": "SUCCESS", "timestamp": "%sT06:09:53.627Z"}""".formatted(DAY))
                .when()
                .put("/api/deployment/" + deploymentId + "/state")
                .then()
                .statusCode(HttpStatus.OK.value());
        return deploymentId;
    }

    /**
     * The bodies list an entity tag without the quotes of the {@code ETag} header.
     */
    private static String headerOf(String entityTag) {
        return "\"" + entityTag + "\"";
    }
}
