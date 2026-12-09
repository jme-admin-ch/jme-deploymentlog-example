package ch.admin.bit.jme.deploymentlog;

import ch.admin.bit.jeap.jme.test.BootServiceSpringIntegrationTestBase;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

@Slf4j
class DeploymentLogExampleIT extends BootServiceSpringIntegrationTestBase {

    static final String AUTH_BASE_URL = "http://localhost:8081/default-oauth-mock-server";
    static final String SERVICE_BASE_URL = "http://localhost:8080/jme-deploymentlog-service";
    private static final String TEST_SYSTEM_NAME = "JME-IT-" + UUID.randomUUID();

    @BeforeAll
    static void startServices() throws Exception {
        // The instance is an OAuth2 resource server: its issuer must be up before it starts
        startService("jme-deploymentlog-auth-scs", AUTH_BASE_URL);
        // Disable flow processing for the separately started service.
        // No docs API index refresh either: it would take the lock the refreshes share in the database for half its
        // interval (minutes) and leave it to DeploymentLogExampleDocIT, whose service could not refresh until it expires.
        startService("jme-deploymentlog-service", SERVICE_BASE_URL, Map.of(
                "jeap.deploymentlog.flow.enabled", "false",
                "jeap.deploymentlog.docs-api.index-refresh-enabled", "false"));
    }

    @Test
    void registerNewDeployment() {
        String deploymentId = registerDeployment();

        String deploymentInfo = given()
                .baseUri(SERVICE_BASE_URL)
                .auth().preemptive().basic("read", "secret")
                .when()
                .get("/api/deployment/" + deploymentId)
                .then()
                .statusCode(HttpStatus.OK.value())
                .extract().body().asString();

        assertThat(deploymentInfo)
                .contains(TEST_SYSTEM_NAME)
                .contains(deploymentId);

    }

    @Test
    void mcpServer_findsTheRegisteredDeployment_withoutAuthentication() {
        String deploymentId = registerDeployment();

        JsonPath deployments = callMcpTool("find_deployments", """
                {"systemName": "%s"}""".formatted(TEST_SYSTEM_NAME));

        assertThat(deployments.getString("filters.systemName")).isEqualTo(TEST_SYSTEM_NAME);
        assertThat(deployments.getList("items.deploymentId", String.class)).contains(deploymentId);
    }

    @Test
    void mcpServer_listsTheSystemsAndTheComponentsOfASystem_withoutAuthentication() {
        String deploymentId = registerDeployment();
        completeDeployment(deploymentId);

        JsonPath systems = callMcpTool("get_systems", "{}");
        assertThat(systems.getInt("items.find { it.name == '%s' }.deployedComponents.DEV".formatted(TEST_SYSTEM_NAME)))
                .isEqualTo(1);

        JsonPath components = callMcpTool("get_components", """
                {"systemName": "%s"}""".formatted(TEST_SYSTEM_NAME));
        assertThat(components.getString("filters.systemName")).isEqualTo(TEST_SYSTEM_NAME);
        assertThat(components.getList("items.componentName", String.class)).containsExactly("TestComponent");
        assertThat(components.getString("items[0].version")).isEqualTo("1.2.70-5");
    }

    /**
     * A tool call as an AI agent sends it: JSON-RPC over the Streamable HTTP MCP endpoint, without credentials.
     * Returns the tool result, which the server sends as JSON text.
     */
    private static JsonPath callMcpTool(String tool, String arguments) {
        JsonPath response = given()
                .baseUri(SERVICE_BASE_URL)
                .contentType(ContentType.JSON)
                .accept("application/json, text/event-stream")
                .body("""
                        {
                            "jsonrpc": "2.0",
                            "id": 1,
                            "method": "tools/call",
                            "params": {
                                "name": "%s",
                                "arguments": %s
                            }
                        }
                        """.formatted(tool, arguments))
                .when()
                .post("/mcp")
                .then()
                .statusCode(HttpStatus.OK.value())
                .extract().jsonPath();

        assertThat(response.getBoolean("result.isError")).isFalse();
        return JsonPath.from(response.getString("result.content[0].text"));
    }

    private static void completeDeployment(String deploymentId) {
        given()
                .baseUri(SERVICE_BASE_URL)
                .auth().preemptive().basic("write", "secret")
                .contentType(ContentType.JSON)
                .body("""
                        {"state": "SUCCESS", "timestamp": "2025-01-05T06:09:53.627Z"}""")
                .when()
                .put("/api/deployment/" + deploymentId + "/state")
                .then()
                .statusCode(HttpStatus.OK.value());
    }

    private static String registerDeployment() {
        String deploymentId = UUID.randomUUID().toString();
        given()
                .baseUri(SERVICE_BASE_URL)
                .auth().preemptive().basic("write", "secret")
                .contentType(ContentType.JSON)
                .body("""
                        {
                            "startedAt": "2025-01-05T05:59:53.627Z",
                            "startedBy": "User1",
                            "environmentName": "DEV",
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
                            }
                        }
                        """.formatted(TEST_SYSTEM_NAME))
                .when()
                .put("/api/deployment/" + deploymentId)
                .then()
                .statusCode(HttpStatus.CREATED.value());
        return deploymentId;
    }
}
