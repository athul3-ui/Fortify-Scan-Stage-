# fortify-sast-pipeline-gate

A Jenkins pipeline stage that runs a full Fortify SAST scan and **breaks the pipeline if Critical or High severity findings are detected**. Drop it into any existing Jenkinsfile and your pipeline won't proceed to deployment unless the code is clean.

---

## The problem it solves

Most CI/CD pipelines run security scans as a reporting step — the scan happens, results get uploaded somewhere, and the pipeline carries on regardless. That means vulnerabilities quietly make it to production because nobody acted on the report in time.

This stage flips that. If the scan finds Critical or High issues that haven't been triaged, the pipeline stops. No merge, no deploy, no exceptions. The only way past it is to either fix the vulnerability or explicitly mark it as a false positive in Fortify SSC.

---

## How it works

The stage runs four steps in sequence:

1. **Clean** — wipes leftover scan artifacts from previous runs so you're always starting fresh
2. **Translate** — parses the source code into Fortify's intermediate format
3. **Scan** — runs the static analysis and produces a `.fpr` results file
4. **Upload + Gate** — pushes results to Fortify SSC and checks them against your failure criteria; if anything matches, the build is marked `UNSTABLE` and then explicitly failed

The gate logic itself is one `script` block at the end — if `currentBuild.result == 'UNSTABLE'` after the upload, the pipeline errors with a clear message pointing developers to SSC.

---

## Setup

### Prerequisites

- Jenkins with the **Fortify plugin** installed (provides the `fortifyUpload` step)
- A Jenkins agent labelled `fortify` with Maven and JDK 1.8+ available
- Fortify SSC configured and reachable from the agent
- Your Jenkinsfile using declarative pipeline syntax

### Adding the stage to your Jenkinsfile

Copy the `stage('SAST-Fortify-Scan-Gate')` block into your `stages {}` section. Put it before any deployment stages — the whole point is to stop bad code before it ships.

```groovy
pipeline {
    stages {
        stage('Build') { ... }
        stage('Unit Tests') { ... }

        // Paste the SAST gate stage here
        stage('SAST-Fortify-Scan-Gate') {
            // ... (see fortify_sast_gate.groovy)
        }

        stage('Deploy') { ... }  // Only reached if scan passes
    }
}
```

---

## Pipeline variables

The stage reads three values from `map_to_apply` — a shared map passed through your pipeline. These should already exist in most parameterised pipelines:

| Variable | What it maps to | Example |
|---|---|---|
| `SERVICE_NAME` | Your microservice or application name | `payment-service` |
| `NAMESPACE` | Kubernetes namespace or environment label | `prod`, `staging` |
| `BRANCH_NAME` | The Git branch being built | `main`, `feature/login-fix` |

If you're not using `map_to_apply`, replace the references like this:

```groovy
// Instead of:
appName: "${map_to_apply.NAMESPACE}-${map_to_apply.SERVICE_NAME}"

// Use:
appName: "${params.NAMESPACE}-${params.SERVICE_NAME}"
// or hardcode for a single-app pipeline:
appName: "prod-payment-service"
```

---

## Application naming in SSC

The stage registers results in SSC using this convention:

```
App Name    →  NAMESPACE-SERVICE_NAME    (e.g. "prod-payment-service")
App Version →  BRANCH_NAME              (e.g. "main", "feature/login-fix")
```

Putting the branch in `appVersion` rather than `appName` means all branches of the same service share one application entry in SSC. You get a separate findings view per branch (via version), but the triage history and suppressed findings carry across — so you're not re-triaging the same false positives every time a new branch is scanned.

---

## Failure criteria

The default criteria fails the build when:
- Severity is **Critical** or **High**
- The finding has **not** been marked as "not an issue" in SSC (i.e. not already triaged)

```
[fortify priority order]:Critical || High AND Analysis:"not an issue"
```

To tighten or loosen this, edit the `failureCriteria` string in the `fortifyUpload` step. Some examples:

```groovy
// Fail only on Critical
failureCriteria: '[fortify priority order]:Critical AND Analysis:"not an issue"'

// Also fail on specific vulnerability categories
failureCriteria: '[fortify priority order]:Critical || High AND Analysis:"not an issue" || [category]:SQL Injection'

// Fail on anything Medium and above
failureCriteria: '[fortify priority order]:Critical || High || Medium AND Analysis:"not an issue"'
```

---

## Handling false positives

If the pipeline fails due to a finding that's a false positive, don't suppress it in the Jenkinsfile — triage it properly in SSC:

1. Open the finding in Fortify SSC
2. Set the **Analysis** tag to `"Not an Issue"` with a comment explaining why
3. Re-run the pipeline — the gate will ignore that finding going forward

This keeps your audit trail clean and means suppressed findings are tracked in SSC, not buried in pipeline config.

---

## SSL flags

The Maven steps include SSL flags (`-Dmaven.wagon.http.ssl.insecure=true` etc.) for internal Maven repositories that use self-signed certificates. If your environment uses a properly trusted cert, remove those flags — they're not needed and shouldn't be used in external-facing environments.

---

## Adapting for a different SAST tool

The gate pattern — run scan, upload, check result, fail if UNSTABLE — works for other tools too. For SonarQube, for example, the same concept applies with the `waitForQualityGate` step:

```groovy
// SonarQube equivalent
script {
    def qg = waitForQualityGate()
    if (qg.status != 'OK') {
        error("Pipeline halted — SonarQube Quality Gate failed: ${qg.status}")
    }
}
```

---

## Requirements summary

- Jenkins declarative pipeline
- Fortify SCA Maven Plugin 20.1.0+
- Jenkins Fortify plugin (for `fortifyUpload`)
- Agent labelled `fortify` with Maven + JDK available
- Fortify SSC accessible from the build agent
