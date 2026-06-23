// ─────────────────────────────────────────────────────────────────────────────
// FORTIFY SAST PIPELINE GATE — Jenkins Declarative Pipeline Stage
// ─────────────────────────────────────────────────────────────────────────────
//
// What this does:
//   Runs a full Fortify SCA scan (clean → translate → scan → upload to SSC)
//   and breaks the pipeline if Critical or High severity findings are found.
//   No clean scan = no merge. Simple as that.
//
// How to use it in your Jenkinsfile:
//   Copy this stage block into your existing pipeline stages{} section.
//   Make sure the variables listed under "Pipeline Variables" below are
//   passed in via your pipeline's parameters or a shared map (map_to_apply).
//
// Pipeline Variables expected (passed via map_to_apply or params):
//   SERVICE_NAME  — Name of the microservice / application (used as app name in SSC)
//   NAMESPACE     — Kubernetes namespace or environment label (e.g. dev, staging, prod)
//   BRANCH_NAME   — Git branch being built (used in appVersion for traceability)
//
// Requirements:
//   - Fortify SCA Maven Plugin 20.1.0+ installed on the build agent
//   - Fortify SSC configured and reachable from the agent
//   - JAVA_HOME set correctly (see config block inside the stage)
//   - Jenkins Pipeline: Fortify plugin for the fortifyUpload step
//   - Agent labelled 'fortify' with Maven and Java available
//
// Failure Criteria:
//   The pipeline is marked UNSTABLE and then explicitly failed if findings meet:
//     - Category: Critical OR High severity
//     - Analysis tag is NOT "not an issue" (i.e. not already triaged/suppressed)
//   Adjust the failureCriteria string below to match your org's policy.
// ─────────────────────────────────────────────────────────────────────────────

stage('SAST-Fortify-Scan-Gate') {
    agent {
        // Run this stage on a dedicated Fortify agent.
        // This keeps Fortify tooling isolated from your main build agent.
        label 'fortify'
    }

    steps {

        // ── Step 1: Clean ──────────────────────────────────────────────────
        // Wipe any leftover .fpr or translation files from previous runs.
        // Skipping tests here since we're only doing security scanning, not building.
        // SSL flags are needed for internal Maven repos with self-signed certs —
        // remove them if your environment uses a trusted cert.
        bat('''mvn com.fortify.sca.plugins.maven:sca-maven-plugin:20.1.0:clean \
            -U \
            -Dmaven.test.skip=true \
            -Dmaven.wagon.http.ssl.insecure=true \
            -Dmaven.wagon.http.ssl.allowall=true \
            -Dmaven.wagon.http.ssl.ignore.validity.dates=true
        ''')

        // ── Step 2: Translate ──────────────────────────────────────────────
        // Translates the source code into Fortify's intermediate format (NST files).
        // This is the step that actually parses your code — it needs JAVA_HOME
        // pointing to the right JDK so Fortify can resolve types correctly.
        bat """
            set JAVA_HOME=C:\\PROGRA~1\\Java\\jdk1.8.0_241
            mvn com.fortify.sca.plugins.maven:sca-maven-plugin:20.1.0:translate \
                -Dmaven.test.skip=true \
                -Dmaven.wagon.http.ssl.insecure=true \
                -Dmaven.wagon.http.ssl.allowall=true \
                -Dmaven.wagon.http.ssl.ignore.validity.dates=true
        """

        // ── Step 3: Scan ───────────────────────────────────────────────────
        // Runs the actual Fortify static analysis on the translated code.
        // This is the slowest step — duration depends on codebase size.
        // Output is a .fpr file that gets uploaded to SSC in the next step.
        bat('''mvn com.fortify.sca.plugins.maven:sca-maven-plugin:20.1.0:scan \
            -Dmaven.test.skip=true \
            -Dmaven.wagon.http.ssl.insecure=true \
            -Dmaven.wagon.http.ssl.allowall=true \
            -Dmaven.wagon.http.ssl.ignore.validity.dates=true
        ''')

        // ── Step 4: Upload to SSC ──────────────────────────────────────────
        // Uploads the scan results (.fpr) to Fortify Software Security Center (SSC).
        //
        // App naming convention: NAMESPACE-SERVICE_NAME
        //   e.g. "prod-payment-service" — makes it easy to filter by environment in SSC
        //
        // App version: BRANCH_NAME
        //   Branch name goes into appVersion so each branch has its own findings view
        //   in SSC. This way you can track feature branch scans separately from main.
        //   Previously branch name was part of the app name — moved to version instead
        //   so the same application entry in SSC consolidates across branches.
        //
        // Failure criteria breakdown:
        //   - [fortify priority order]:Critical || High  → fail on Critical or High findings
        //   - Analysis:"not an issue"                   → ignore findings already triaged
        //   Adjust this string to match your security policy.
        //   Common additions: [category]:SQL Injection || [category]:Command Injection
        fortifyUpload appName: "${map_to_apply.NAMESPACE}-${map_to_apply.SERVICE_NAME}",
                      appVersion: "${map_to_apply.BRANCH_NAME}",
                      failureCriteria: '[fortify priority order]:Critical || High AND Analysis:"not an issue"',
                      filterSet: '',
                      pollingInterval: '',
                      resultsFile: ''

        // ── Step 5: Pipeline Gate ──────────────────────────────────────────
        // If the upload + SSC analysis marked this build UNSTABLE (meaning findings
        // met the failure criteria above), we explicitly fail the pipeline here.
        // This prevents the build from quietly continuing to deployment stages
        // with unresolved Critical/High vulnerabilities.
        script {
            if (currentBuild.result == 'UNSTABLE') {
                error('Pipeline halted — Fortify scan found Critical/High severity issues. ' +
                      'Review findings in Fortify SSC before merging or deploying. ' +
                      'If a finding is a false positive, triage it as "not an issue" in SSC and re-run.')
            }
        }
    }
}
