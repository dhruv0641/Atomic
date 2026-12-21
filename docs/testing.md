# Testing strategy

## Existing setup and worker-test extension

Friday has ten Android modules, AGP 9.5.3, Kotlin 2.2.10, Hilt 2.61/KSP, JUnit 4.13.2, AndroidX JUnit 1.3.0, Espresso 3.7.0 and Compose tests using BOM 2026.09.00. App screens are Compose with a CameraX PreviewView interop surface. Instrumentation runs with AndroidJUnitRunner against the production FridayApplication/Hilt graph; debug-only entrypoints expose selected bindings for interoperability/privacy checks.

Local tests use constructor fakes for business logic. No MockK/Mockito, Robolectric, Dropshots or screenshot plugin is currently configured. These are not needed for the scheduling policy/worker contract. SQLCipher/Room migrations and platform lifecycle behavior run on the connected OnePlus 12. Native-consent tests use bounded accessibility actions; ordinary UI tests use semantic matchers.

WorkManager worker tests use work-testing at the production WorkManager version, TestListenableWorkerBuilder and a fake runner via WorkerFactory. This avoids replacing the application graph or resetting WorkManager's process-wide singleton. Production Hilt/storage integration is checked separately on-device. Hilt's testing guide was consulted; constructor fakes need no Hilt test components.

JaCoCo 0.8.15 unit coverage is enabled through AGP's debug enableUnitTestCoverage and testCoverage.jacocoVersion settings. Execution data is under per-module build/outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec. Run :core:createDebugUnitTestCoverageReport or the equivalent module task to generate build/reports/coverage/test/debug/index.html. Core/settings report generation has been verified. This does not instrument production APKs or device tests. There is no coverage threshold or claimed coverage percentage. Screenshot/navigation infrastructure will be added when those workflows need it rather than changing the existing runner for worker tests.

## Commands

PowerShell in the project root needs Android Studio's JBR:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat testDebugUnitTest lintDebug '-Pksp.incremental=false' --no-configuration-cache --console=plain
.\gradlew.bat :app:installDebug :app:installDebugAndroidTest '-Pksp.incremental=false' --no-configuration-cache --console=plain
```

The KSP flag avoids this project's recurring incremental snapshot-count mismatch. Use focused module checks while implementing; full regression is required at phase integration.

Device tests use in-place installation, followed by direct instrumentation, preserving app data/permissions:

```powershell
& 'C:\Users\dobar_zdc9vhh\AppData\Local\Android\Sdk\platform-tools\adb.exe' shell am instrument -w -r -e timeout_msec 90000 com.friday.assistant.test/androidx.test.runner.AndroidJUnitRunner
```

Use -e class with a comma-separated fully qualified class list for targeted runs. Avoid connectedDebugAndroidTest here: its device cleanup previously removed both debug installations. Do not uninstall, clear app data or print keys to repair a test.

Fixtures use unique app-cache/database IDs and restore settings/remove their own rows. Assertions verify outcomes, privacy boundaries, cancellation/resource cleanup and upgrade preservation. OCR quality numbers are synthetic smoke measurements, not corpus accuracy claims. Tests never send real messages or upload real images to a paid provider; network interoperability uses loopback servers.
