# Phase 1 · Session 1

Start from a short local path, for example C:\dev\session. Keep the hidden .mvn folder and package-lock.json. Open the directory containing this README in VS Code. No repository setup, database, Docker, credentials or real filing data is needed.

## Prerequisites

Install a JDK 21 (compiler and runtime) and Node.js 24 with npm. If absent on Windows, the following PowerShell commands install the selected major versions from package managers. Check package publisher and available versions before installation.

    winget install --id EclipseAdoptium.Temurin.21.JDK --exact
    winget show --id OpenJS.NodeJS.LTS --exact --versions

For Node, choose a 24.x Windows installer from https://nodejs.org/dist/latest-v24.x/ matching your system, e.g. x64.msi for x64. Leave a compatible existing installation in place. Restart your terminal after installation.

    java -version
    javac -version
    node --version
    npm.cmd --version

Use Java 21 for both java and javac. If Maven detects a different Java, set JAVA_HOME in your terminal to your installed JDK directory, without the bin suffix. Maven Wrapper downloads Maven 3.9.11 on first use. First-run installations require internet access to Maven Central and the npm registry.

## Terminal A • PowerShell from the project root

    Set-Location services/filing-core
    .\mvnw.cmd --version
    .\mvnw.cmd test
    .\mvnw.cmd spring-boot:run

The test starts Spring on a random port. The last command runs the application on 127.0.0.1 port 8080. Leave it running. On macOS or Linux use ./mvnw in place of .\mvnw.cmd and cd in place of Set-Location.

## Terminal B • a new PowerShell window from the project root

    Invoke-RestMethod http://127.0.0.1:8080/v1/system/status
    Set-Location apps/web
    npm.cmd ci
    npm.cmd run build
    npm.cmd run dev

Invoke-RestMethod makes a read request and decodes JSON. Set-Location changes folders. npm ci installs the locked dependency tree into this project's node_modules folder. The build checks types before bundling. The dev command serves the interactive application with the API proxy. On macOS or Linux use curl for the first request and npm instead of npm.cmd.

Visit http://127.0.0.1:5173/ and inspect Network in browser developer tools. The response should contain status UP, mode SIMULATION and service filing-core. The UI displays the most recent check. Stop Terminal A with Ctrl+C and click Check connection. Expect Unavailable. Restart A and click again. Expect Connected. Stop both processes with Ctrl+C when finished.

## Troubleshooting

- Wrong directory or missing wrapper file. Locate pom.xml and .mvn/wrapper under services/filing-core. Extract the entire ZIP.
- Port occupied. Identify the listener with Get-NetTCPConnection -LocalPort 8080,5173. Close only your own known conflicting process. Keep both server and proxy settings consistent.
- Maven TLS errors. Check your proxy and approved Java trust configuration. Do not disable certificate validation.
- Frontend error. Inspect the direct endpoint first. A refused connection means the check could not reach the API. HTTP errors, invalid JSON and unexpected modes also show Unavailable.
- The dev proxy belongs to Vite's development server. A deployed build needs equivalent routing. No production deployment is included.

## Exercise

Change only the Java mode to LIVE locally. Predict which assertion will fail, run the test, then restore SIMULATION and run again. This string changes only the response. No court client exists. Explain why knowing the type at compile time cannot guarantee what a remote server sends.
