# JME DeploymentLog Example

This example project shows how to assemble a runnable deployment-log service out of the
[jeap-deploymentlog-service](https://github.com/jeap-admin-ch/jeap-deploymentlog-service) modules. They contain all
the necessary components (REST API, docs API, persistence, security) to set up a deployment-log service instance;
this project wires them up with a minimal `pom.xml`/configuration, a PostgreSQL database and an OAuth mock server,
without any custom application code of its own.

| Module                       | Content                                                                              |
|------------------------------|--------------------------------------------------------------------------------------|
| `jme-deploymentlog-service`  | The deployment-log service instance                                                  |
| `jme-deploymentlog-auth-scs` | An OAuth mock server issuing the tokens of the docs API, on port 8081                |
| `jme-deploymentlog-test`     | The integration tests, starting both services                                        |

## What this example demonstrates

A deployment log records, per system and environment, which component version was deployed, when, by whom, and
which artifact was used — used to answer "what is running where" questions. This example shows the minimal setup
needed to run such a service:

- Depending on `jeap-deploymentlog-web` to get the deployment-log REST API and persistence out of the box.
- Configuring the OAuth2 resource server every instance needs (`jeap.security.oauth2.resourceserver.system-name`
  and `…authorization-server.issuer`) for the read-only
  [docs API](https://github.com/jeap-admin-ch/jeap-deploymentlog-service/blob/master/docs/docs-api.md) the jEAP Doc
  Service generates the deployment documentation from (see [Docs API](#docs-api)).
- Adding the optional `jeap-deploymentlog-mcp` module to offer an [MCP](https://modelcontextprotocol.io) server, so
  AI agents can read the deployed versions and search the deployment history (see [MCP server](#mcp-server)).
- `application.yml` configuring the service name, database schema, and enabling Swagger.
- A PostgreSQL database provisioned via `docker/docker-compose.yml`.
- An integration test (`DeploymentLogExampleIT`) that starts the service and exercises its API end to end:
  registering a new deployment via `PUT /api/deployment/{id}` (with basic-auth `write` credentials), then reading
  it back via `GET /api/deployment/{id}` (with basic-auth `read` credentials) and via the MCP tools
  `find_deployments`, `get_systems` and `get_components`.
- An integration test (`DeploymentLogExampleDocIT`) that reads the docs API with a token of the OAuth mock server, as
  the jEAP Doc Service does.

## Prerequisites

To use this project, ensure you have the following installed:

1. **Java Development Kit (JDK)**: Version 25.
2. **Docker**: For running the required infrastructure.

**Note:** Use the provided maven wrapper to build and run the project.

## Getting started

### Infrastructure

Before the examples can be started the infrastructure has to be started using docker. This starts the PostgreSQL
database the deployment-log service persists its data to:

```shell
docker-compose -f docker/docker-compose.yml up
```

### Build

The project itself can be built with a simple

```shell
./mvnw install
```

### Start

Start the OAuth mock server first, the service needs its issuer to start:

```shell
./mvnw spring-boot:run -Dspring-boot.run.profiles=local --projects jme-deploymentlog-auth-scs
./mvnw spring-boot:run -Dspring-boot.run.profiles=local --projects jme-deploymentlog-service
```

### Trying it out

Once the application is running, open the Swagger UI at
[http://localhost:8080/jme-deploymentlog-service/swagger-ui.html](http://localhost:8080/jme-deploymentlog-service/swagger-ui.html)
to explore the deployment-log API — registering a deployment (`PUT /api/deployment/{id}`) requires basic-auth
credentials with a `write` role, reading one back (`GET /api/deployment/{id}`) requires a `read` role. See
`DeploymentLogExampleIT` for a runnable end-to-end example of both calls.

## Docs API

The docs API under `http://localhost:8080/jme-deploymentlog-service/docs-api` requires a bearer token with the role
`jme_@deployment-documentation_#read`. The OAuth mock server issues one to the client `jme-deploymentlog-doc-client`:

```shell
TOKEN=$(curl -s -d grant_type=client_credentials -d client_id=jme-deploymentlog-doc-client -d client_secret=secret \
  http://localhost:8081/default-oauth-mock-server/oauth2/token | jq -r .access_token)
curl -H "Authorization: Bearer $TOKEN" http://localhost:8080/jme-deploymentlog-service/docs-api/systems
```

Without a token the docs API answers `401`, with a token lacking the role (client
`jme-deploymentlog-no-role-client`) `403`.

## MCP server

The dependency on `jeap-deploymentlog-mcp` is all it takes: the service then also offers a Streamable HTTP MCP
server at `http://localhost:8080/jme-deploymentlog-service/mcp` with the read-only tools `get_systems`,
`get_components` (the components of one system), `get_deployed_version` and `find_deployments`. The MCP endpoint is
open, it requires no authentication; the REST API keeps its basic authentication. As the instance is an OAuth2
resource server, the MCP endpoint publishes its OAuth metadata, naming `jeap.mcp.security.resource-uri`, and rejects
an invalid token.

Connect an MCP client to the running service, for example:

```shell
# Claude Code
claude mcp add --transport http deploymentlog http://localhost:8080/jme-deploymentlog-service/mcp

# GitHub Copilot CLI
copilot mcp add --transport http deploymentlog http://localhost:8080/jme-deploymentlog-service/mcp
```

Then ask the agent e.g. which versions of a system are deployed on `DEV`, after registering a deployment as described
above. The
tools, their parameters and the operating limits are described in the
[MCP server documentation](https://github.com/jeap-admin-ch/jeap-deploymentlog-service/blob/master/docs/mcp.md) of
the DeploymentLog service.

## Profiles

* **application-local:** Contains all configurations for running the application locally.

## Changes

This library is versioned using [Semantic Versioning](http://semver.org/) and all changes are documented in
[CHANGELOG.md](./CHANGELOG.md) following the format defined in [Keep a Changelog](http://keepachangelog.com/).

## Note

This repository is part of the open source distribution of JME. See [github.com/jme-admin-ch/jme](https://github.com/jme-admin-ch/jme)
for more information.

## License

This repository is Open Source Software licensed under the [Apache License 2.0](./LICENSE).
