import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.impl.capitalizeFirstChar
import java.io.ByteArrayOutputStream
import java.util.Properties
import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    // THE PLUGIN ONLY, NEVER ITS RUNTIME LIBRARY.
    //
    // It reads the real release dependency graph and writes two raw resources,
    // res/raw/third_party_license_metadata (one "offset:length name" line per component) and
    // res/raw/third_party_licenses (the texts those offsets point into). Generated, so the list
    // cannot rot as dependencies change; and it picks up ML Kit's OWN bundled third-party blob
    // (TensorFlow Lite, OpenCV, libjpeg-turbo, ICU, zlib and the rest of the scanner and OCR
    // natives), which nothing derived from POM metadata alone would ever see.
    //
    // `com.google.android.gms:play-services-oss-licenses` — the library that ships Google's own
    // OssLicensesMenuActivity — is deliberately NOT a dependency. It costs 26 extra modules,
    // among them com.google.android.material, recyclerview, viewpager2, constraintlayout and
    // cardview, and its activity is an AppCompatActivity needing a Theme.AppCompat descendant.
    // This app's window theme is android:Theme.DeviceDefault with no Material Components
    // (themes.xml, rule 2) and its screens are Compose. So LicencesScreen reads the two generated
    // resources itself and draws them in the family's look, beside the Rust core's own list.
    //
    // Measured 29 Oct 2026: the resources generate identically with the library absent, and the
    // merged RELEASE manifest's permission set does not change — which, for an app whose published
    // claim is that it declares none, is the only thing that could have ruled this plugin out.
    alias(libs.plugins.oss.licenses)
}

// Release signing.
//
// The four inputs come from keystore/release-signing.properties (git-ignored, as is keystore/
// and every *.p12/*.jks/*.keystore) or from FOURPDFS_RELEASE_* environment variables. The
// keystore file itself lives OUTSIDE the repository.
// With any input missing, a release build FAILS with a sentence saying so: it never falls back
// to debug signing, because the first release signature is permanent and a wrongly-signed one is
// worse than none. Only the first four bytes of the store file are read here, to reject
// non-keystore bytes; no key is loaded and no password is ever printed.
val releaseSigningPropertiesFile = rootProject.file("keystore/release-signing.properties")
val releaseSigningProperties = Properties().apply {
    if (releaseSigningPropertiesFile.isFile) releaseSigningPropertiesFile.inputStream().use { load(it) }
}
// A property that is PRESENT BUT BLANK is absent, and must fall through to the environment.
// Properties.getProperty returns "" for `storePassword=`, not null, so an elvis on the raw
// value never reaches getenv: a correctly exported FOURPDFS_/FOURSCREENSHOTS_RELEASE_* was
// silently ignored and the build then reported the input "absent". Measured 31 Oct 2026 on
// 4PDFs, whose file carries the two password keys with nothing after the `=`.
fun releaseSigningInput(property: String, env: String): String? =
    releaseSigningProperties.getProperty(property)?.trim()?.takeIf { it.isNotEmpty() }
        ?: System.getenv(env)?.trim()?.takeIf { it.isNotEmpty() }
val releaseStoreFilePath = releaseSigningInput("storeFile", "FOURPDFS_RELEASE_STORE_FILE")
val releaseStorePassword = releaseSigningInput("storePassword", "FOURPDFS_RELEASE_STORE_PASSWORD")
val releaseKeyAlias = releaseSigningInput("keyAlias", "FOURPDFS_RELEASE_KEY_ALIAS")
val releaseKeyPassword = releaseSigningInput("keyPassword", "FOURPDFS_RELEASE_KEY_PASSWORD")
val releaseStoreFile: File? = releaseStoreFilePath?.let { rootProject.file(it) }
val releaseSigningProblems: List<String> = buildList {
    if (releaseStoreFilePath == null) add("storeFile is absent (property `storeFile` / env FOURPDFS_RELEASE_STORE_FILE)")
    if (releaseStorePassword == null) add("storePassword is absent (property `storePassword` / env FOURPDFS_RELEASE_STORE_PASSWORD)")
    if (releaseKeyAlias == null) add("keyAlias is absent (property `keyAlias` / env FOURPDFS_RELEASE_KEY_ALIAS)")
    if (releaseKeyPassword == null) add("keyPassword is absent (property `keyPassword` / env FOURPDFS_RELEASE_KEY_PASSWORD)")
    val f = releaseStoreFile
    if (f != null) {
        if (!f.isFile) add("storeFile does not resolve to a file: ${f.absolutePath}")
        else {
            val header = ByteArray(4)
            val read = f.inputStream().use { it.read(header) }
            val pkcs12 = read >= 1 && header[0] == 0x30.toByte()
            val jks = read >= 4 && header[0] == 0xFE.toByte() && header[1] == 0xED.toByte() &&
                header[2] == 0xFE.toByte() && header[3] == 0xED.toByte()
            if (!pkcs12 && !jks) add("storeFile is not a keystore (neither PKCS#12 nor JKS): ${f.absolutePath}")
        }
    }
}
val releaseSigningIsComplete = releaseSigningProblems.isEmpty()

/**
 * The SHA-256 of the certificate the published 4PDFs is signed with (lower-case hex, no colons),
 * as `keytool -list -v` prints it. It is public: every released APK carries it.
 * verifyReleaseCertificate fails a release build signed with any other key (the debug key, or
 * another app's), because the sibling "4" apps recognise 4PDFs by THIS digest and by nothing else.
 *
 * A FORK MUST CHANGE THIS. You do not have the key, and should not want it: set the value to your
 * own certificate's digest, or to `null` to switch the check off, before building a release.
 */
val expectedReleaseCertificateSha256: String? =
    "52bf661f8b14e2fbf716bb6a432645ca88ce8e2b8ad46360fbacb689c8ed49cc"

// No network permission, ever: all processing stays on the device. ML Kit merges INTERNET and
// ACCESS_NETWORK_STATE; the manifest removes them, and checkForbiddenPermissions makes sure
// nothing adds them back. A new permission is a decision, never a side effect: the published
// privacy policy says the app declares none.
val forbiddenPermissions = listOf(
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.ACCESS_WIFI_STATE",
    "android.permission.CHANGE_WIFI_MULTICAST_STATE",
    "android.permission.READ_EXTERNAL_STORAGE",
    "android.permission.WRITE_EXTERNAL_STORAGE",
    "android.permission.MANAGE_EXTERNAL_STORAGE",
)

val rustNdkVersion = "30.0.16248370"
// `-Pscanner.abis=arm64-v8a` restricts a build to one ABI (faster device test installs).
val rustAbis = (project.findProperty("scanner.abis") as String?)
    ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
    ?: listOf("arm64-v8a", "x86_64")
// Material 3 dynamic colour is on and ungated (FAMILY-LOOK.md rule 1), which needs API 31; the
// family's apps are all minSdk 31+. Both test devices run API 34+.
val rustMinSdk = 31

android {
    namespace = "uk.mr_biz.fourpdfs"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    ndkVersion = rustNdkVersion

    defaultConfig {
        // Family id pattern (4Screenshots: uk.mr_biz.fourscreenshots).
        applicationId = "uk.mr_biz.fourpdfs"
        minSdk = rustMinSdk
        targetSdk = 37
        versionCode = 13
        versionName = "0.3.10"
        // The instrumented suite (src/androidTest). It is never run through a Gradle
        // `connected*` task, which installs on every attached device: the command is in the
        // header of `SafStoreRouteTest`.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += rustAbis
        }
    }

    signingConfigs {
        // Only when every input is present and the store file is keystore-shaped; otherwise
        // release has NO signing config and validateReleaseSigning stops the build with the reason.
        if (releaseSigningIsComplete) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            // P3 — R8 ON. Play's dashboard reported "Obfuscation (0%)" against the unshrunk build.
            // Measured 28 Nov 2026: uncompressed DEX went from 26,253,736 bytes (three files) to
            // 3,789,392 (one file), below the 10 MB floor under which that alert does not apply.
            //
            // NO JVM TEST EXERCISES THIS. The gate is a scan on a device running THIS build type:
            // the scanner, the recogniser, the JNI bridge and the Rust core in one capture. The
            // keep rules, and which of them were measured as against copied, are in the file.
            optimization {
                enable = true
            }
            proguardFiles("proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        compose = true
        // AGP 8 stopped generating BuildConfig unless asked, and 4PDFs had never asked, which is
        // part of why the version reached no surface in the app. About's "This build" line is the
        // one reader of VERSION_NAME / VERSION_CODE; both come from defaultConfig above, so the
        // number shown is the number uploaded and cannot be typed in a second place.
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

/**
 * Builds `libfourpdfs.so` for every ABI with `cargo ndk`, into `<outputDir>/<abi>/`, the layout
 * AGP expects for a jniLibs directory. (The org.mozilla rust-android plugin, the spec's first
 * choice, relies on AGP's legacy `AppExtension`, which AGP 9 removed.)
 */
abstract class CargoNdkBuild @Inject constructor(private val execOps: ExecOperations) : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input
    abstract val abis: ListProperty<String>

    @get:Input
    abstract val apiLevel: Property<Int>

    @get:Input
    abstract val release: Property<Boolean>

    @get:Input
    abstract val cargoPackage: Property<String>

    @get:Internal
    abstract val workspaceDir: DirectoryProperty

    @get:Internal
    abstract val ndkDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    private fun cargoExecutable(): String {
        val home = System.getProperty("user.home")
        val candidates = listOf(System.getenv("CARGO"), "$home/.cargo/bin/cargo").filterNotNull()
        return candidates.firstOrNull { File(it).canExecute() } ?: "cargo"
    }

    @TaskAction
    fun build() {
        val out = outputDir.get().asFile
        out.mkdirs()
        val cargo = cargoExecutable()
        val args = mutableListOf(cargo, "ndk", "--platform", apiLevel.get().toString())
        abis.get().forEach { args += listOf("--target", it) }
        args += listOf("--output-dir", out.absolutePath, "build", "-p", cargoPackage.get())
        if (release.get()) args += "--release"
        logger.lifecycle("cargo-ndk: ${args.joinToString(" ")}")
        // THE CARGO WE CHOSE MUST GO FIRST ON THE CHILD'S PATH, and calling it by absolute path
        // is not enough. `cargo ndk` is a subcommand: cargo-ndk re-resolves `cargo` and `rustc`
        // from PATH for the inner build. Measured 1 Nov 2026 on a machine where Debian's
        // /usr/bin/rustc (rust-1.93) precedes ~/.cargo/bin: the task failed with "rustc 1.93.1 is
        // not supported by the following packages: … requires rustc 1.95" while ~/.cargo/bin/rustc
        // was 1.99.1 and the absolute cargo path above was already in use.
        //
        // ONLY WHEN WE CHOSE A CARGO BY PATH. [cargoExecutable] falls back to the bare name
        // `cargo`, and `File("cargo").absoluteFile.parent` is then the Gradle process's working
        // directory — an unrelated directory at the FRONT of the child's PATH, which is a
        // silent-wrong-build waiting to happen rather than a loud failure. With no cargo of our
        // choosing there is nothing to put first, so the child keeps the PATH it inherited and
        // `cargo` resolves the way the shell would resolve it. Either decision is logged, because
        // which toolchain built the library is not a thing to have to guess afterwards.
        val cargoBin = File(cargo).takeIf { it.isAbsolute && it.isFile && it.canExecute() }?.parent
        execOps.exec {
            workingDir = workspaceDir.get().asFile
            environment("ANDROID_NDK_HOME", ndkDir.get().asFile.absolutePath)
            if (cargoBin != null) {
                // A null or empty inherited PATH must not become a trailing separator: on POSIX an
                // empty entry means the current directory, the very thing this guard is avoiding.
                val inherited = System.getenv("PATH")
                environment(
                    "PATH",
                    if (inherited.isNullOrEmpty()) cargoBin else cargoBin + File.pathSeparator + inherited,
                )
                logger.lifecycle("cargo-ndk: PATH led by $cargoBin")
            } else {
                logger.lifecycle("cargo-ndk: no cargo chosen by path ($cargo), leaving PATH as inherited")
            }
            commandLine(args)
        }
    }
}

/** Fails the build unless the merged manifest of a variant declares none of [forbiddenPermissions]. */
abstract class CheckForbiddenPermissions : DefaultTask() {
    @get:InputFile
    abstract val mergedManifest: RegularFileProperty

    @get:Input
    abstract val forbidden: ListProperty<String>

    @TaskAction
    fun check() {
        val text = mergedManifest.get().asFile.readText()
        val declared = Regex("<uses-permission[^>]*android:name=\"([^\"]+)\"").findAll(text).map { it.groupValues[1] }.toSet()
        val found = forbidden.get().filter { it in declared }
        if (found.isNotEmpty()) {
            throw GradleException(
                "The merged manifest declares a forbidden permission: ${found.joinToString()}. " +
                    "This app declares no permissions; a new one is the owner's decision (see build.gradle.kts)."
            )
        }
        logger.lifecycle("Permissions declared: ${if (declared.isEmpty()) "none" else declared.sorted().joinToString()}")
    }
}

/**
 * Fails the build if any intent-filter admits the browser, i.e. carries
 * `android.intent.category.BROWSABLE`.
 *
 * **4PDFs answers no web-launched intent.** `fourpdfs://` names its verbs so 4Zones can offer
 * them as links, and that filter is deliberately resolvable only by an app that knows the
 * address. The rule: a custom-scheme address that makes an app DO something must never be
 * browsable, because a browsable filter lets any web page fire it with no dialog and no sign
 * that it happened. This task is so that 4PDFs cannot acquire the category by accident, from a
 * merged library manifest or a copied filter.
 *
 * Structural, not a text search: it reads the category elements of each intent-filter, so a
 * comment mentioning the name cannot trip it and a comment cannot hide it either. Adding a
 * browsable filter would mean changing this task deliberately.
 */
abstract class CheckNoBrowsableTrigger : DefaultTask() {
    @get:InputFile
    abstract val mergedManifest: RegularFileProperty

    @TaskAction
    fun check() {
        val text = mergedManifest.get().asFile.readText()
        val filters = Regex("<intent-filter[^>]*>(.*?)</intent-filter>", RegexOption.DOT_MATCHES_ALL)
            .findAll(text).map { it.groupValues[1] }
        val offenders = filters.filter { body ->
            Regex("<category[^>]*android:name=\"([^\"]+)\"").findAll(body)
                .any { it.groupValues[1] == "android.intent.category.BROWSABLE" }
        }.toList()
        if (offenders.isNotEmpty()) {
            throw GradleException(
                "The merged manifest has ${offenders.size} intent-filter(s) admitting the browser. " +
                    "4PDFs answers no web-launched intent; see CheckNoBrowsableTrigger in build.gradle.kts."
            )
        }
        logger.lifecycle("No intent-filter admits the browser.")
    }
}

/**
 * Fails a build whose generated open-source licence list is unusable. LicencesScreen skips a
 * malformed row rather than refusing to open, which is right at runtime and wrong here: it would
 * ship a quietly short list. In particular a RELEASE must carry a real list — the plugin writes a
 * one-row "only in build variants where AGP generates a dependency list" note otherwise, and a
 * release shipping that note would claim an attribution the app has not made.
 *
 * The parsing is deliberately the same rule as LicenceList.kt: "<offset>:<length> <name>", byte
 * offsets into the blob.
 */
abstract class CheckGeneratedLicences : DefaultTask() {
    @get:InputFile
    abstract val metadata: RegularFileProperty

    @get:InputFile
    abstract val licences: RegularFileProperty

    /** The checked-in Rust list, which must be present and must parse on every variant. */
    @get:InputFile
    abstract val rustLicences: RegularFileProperty

    @get:Input
    abstract val requireRealList: Property<Boolean>

    @get:Input
    abstract val minimumComponents: Property<Int>

    @TaskAction
    fun check() {
        val blob = licences.get().asFile.readBytes()
        val line = Regex("""^(\d+):(\d+) (.+)$""")
        val problems = mutableListOf<String>()
        var components = 0
        var placeholder = false
        metadata.get().asFile.readLines().filter { it.isNotBlank() }.forEach { raw ->
            val m = line.matchEntire(raw.trim())
            if (m == null) {
                problems += "unparseable metadata line: \"$raw\""
                return@forEach
            }
            val offset = m.groupValues[1].toInt()
            val length = m.groupValues[2].toInt()
            if (length <= 0) problems += "zero-length licence for ${m.groupValues[3]}"
            else if (offset + length > blob.size) {
                problems += "${m.groupValues[3]} points at $offset..${offset + length} of a ${blob.size}-byte blob"
            } else {
                components++
                if (String(blob, offset, length).startsWith("Licenses are only provided in build variants")) {
                    placeholder = true
                }
            }
        }
        if (requireRealList.get()) {
            if (placeholder) problems += "the generator wrote its \"no dependency list\" note, not a licence list"
            if (components < minimumComponents.get()) {
                problems += "only $components Android components listed; expected at least ${minimumComponents.get()}"
            }
        }

        // The Rust half is checked in, so it can go stale or be truncated in a way the Android half
        // cannot. Its records must parse, and a body must not contain the sentinel that delimits
        // them (android/scripts/generate-rust-licences.sh checks the same thing when it writes).
        val rust = rustLicences.get().asFile.readText()
        val records = rust.split("===4PDFS-LICENCE=== ").drop(1)
        if (records.isEmpty()) problems += "the Rust licence list has no records; re-run android/scripts/generate-rust-licences.sh"
        records.forEach { record ->
            val usedBy = record.substringAfter('\n', "").substringBefore('\n')
            val name = record.substringBefore('\n').trim()
            if (!usedBy.startsWith("===4PDFS-USED-BY=== ")) problems += "Rust record \"$name\" has no used-by line"
            val text = record.substringAfter('\n', "").substringAfter('\n', "")
            if (text.isBlank()) problems += "Rust record \"$name\" has no licence text"
            if (text.contains("===4PDFS-LICENCE===")) problems += "a Rust licence body contains the record sentinel"
        }

        if (problems.isNotEmpty()) {
            throw GradleException(
                "The generated open-source licence list is not usable, so this build stops: " +
                    problems.joinToString("; ") + ". LicencesScreen shows these files; a short or " +
                    "broken list is an attribution this app has not actually made."
            )
        }
        logger.lifecycle(
            "Open-source licences: $components Android components" +
                (if (placeholder) " (generator note only)" else "") +
                ", ${records.size} Rust licence records"
        )
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        // Runs first on any release build, before the Rust compile, so a missing key costs seconds.
        val validate = tasks.register("validateReleaseSigning") {
            group = "verification"
            description = "Fails a release build whose signing inputs are missing or malformed"
            val problems = releaseSigningProblems
            doLast {
                if (problems.isNotEmpty()) {
                    throw GradleException(
                        "Release signing is not configured, so this release build stops here: " +
                            problems.joinToString("; ") +
                            ". Put the four inputs in keystore/release-signing.properties or the " +
                            "FOURPDFS_RELEASE_* environment; the keystore itself stays outside the repository."
                    )
                }
                logger.lifecycle("Release signing inputs present (key: ${releaseStoreFile?.name})")
            }
        }
        tasks.matching { it.name == "pre${variant.name.capitalizeFirstChar()}Build" }
            .configureEach { dependsOn(validate) }
    }
    onVariants { variant ->
        val permissionCheck = tasks.register<CheckForbiddenPermissions>(
            "checkForbiddenPermissions${variant.name.capitalizeFirstChar()}"
        ) {
            group = "verification"
            description = "Fails the ${variant.name} build if the merged manifest declares a forbidden permission"
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            forbidden.set(forbiddenPermissions)
        }
        tasks.matching { it.name == "assemble${variant.name.capitalizeFirstChar()}" || it.name == "bundle${variant.name.capitalizeFirstChar()}" }
            .configureEach { dependsOn(permissionCheck) }

        val browsableCheck = tasks.register<CheckNoBrowsableTrigger>(
            "checkNoBrowsableTrigger${variant.name.capitalizeFirstChar()}"
        ) {
            group = "verification"
            description = "Fails the ${variant.name} build if any intent-filter admits the browser"
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
        }
        tasks.matching { it.name == "assemble${variant.name.capitalizeFirstChar()}" || it.name == "bundle${variant.name.capitalizeFirstChar()}" }
            .configureEach { dependsOn(browsableCheck) }

        val licenceCheck = tasks.register<CheckGeneratedLicences>(
            "checkGeneratedLicences${variant.name.capitalizeFirstChar()}"
        ) {
            group = "verification"
            description = "Fails the ${variant.name} build if the generated licence lists are broken or short"
            val generated = layout.buildDirectory.dir("generated/res/${variant.name}OssLicensesTask/raw")
            metadata.set(generated.map { it.file("third_party_license_metadata") })
            licences.set(generated.map { it.file("third_party_licenses") })
            rustLicences.set(layout.projectDirectory.file("src/main/res/raw/rust_licences.txt"))
            // Only a release carries a real Android list: AGP generates the dependency list it is
            // built from for release alone (measured 29 Oct 2026 — debug gets the generator's note).
            requireRealList.set(variant.buildType == "release")
            // The floor catches generation failing, not dependencies changing.
            minimumComponents.set(100)
            dependsOn("${variant.name}OssLicensesTask")
        }
        tasks.matching { it.name == "assemble${variant.name.capitalizeFirstChar()}" || it.name == "bundle${variant.name.capitalizeFirstChar()}" }
            .configureEach { dependsOn(licenceCheck) }

        val workspace = rootProject.layout.projectDirectory.dir("..")
        val task = tasks.register<CargoNdkBuild>("cargoNdk${variant.name.capitalizeFirstChar()}") {
            group = "build"
            description = "Builds the Rust library for the ${variant.name} variant with cargo-ndk"
            sources.from(
                workspace.file("Cargo.toml"),
                workspace.file("Cargo.lock"),
                workspace.dir("crates"),
            )
            abis.set(rustAbis)
            apiLevel.set(rustMinSdk)
            release.set(variant.buildType == "release")
            cargoPackage.set("scan-jni")
            workspaceDir.set(workspace)
            ndkDir.set(sdkComponents.ndkDirectory)
            outputDir.set(layout.buildDirectory.dir("rustJniLibs/${variant.name}"))
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(task, CargoNdkBuild::outputDir)
    }
}

/**
 * Checks the signing certificate of the release APK against [expectedReleaseCertificateSha256]
 * with apksigner, so a release signed with the wrong key (the debug key, another family app's)
 * never leaves the machine. Skipped while no release key exists.
 */
abstract class VerifyReleaseCertificate @Inject constructor(private val execOps: ExecOperations) : DefaultTask() {
    @get:InputDirectory
    abstract val apkDir: DirectoryProperty

    @get:Input
    abstract val expectedSha256: Property<String>

    @get:Internal
    abstract val apksigner: RegularFileProperty

    @TaskAction
    fun verify() {
        val apk = apkDir.get().asFile.listFiles { f -> f.extension == "apk" }?.firstOrNull()
            ?: throw GradleException("no release APK in ${apkDir.get().asFile}")
        val out = ByteArrayOutputStream()
        execOps.exec {
            commandLine(apksigner.get().asFile.absolutePath, "verify", "--print-certs", apk.absolutePath)
            standardOutput = out
        }
        val digest = Regex("SHA-256 digest: ([0-9a-f]+)").find(out.toString())?.groupValues?.get(1)
            ?: throw GradleException("apksigner printed no SHA-256 digest for ${apk.name}")
        if (digest != expectedSha256.get()) {
            throw GradleException(
                "${apk.name} is signed with certificate $digest, not the release certificate " +
                    "${expectedSha256.get()}. Do not ship it."
            )
        }
        logger.lifecycle("${apk.name} is signed with the release certificate")
    }
}

expectedReleaseCertificateSha256?.let { expected ->
    androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
        val verify = tasks.register<VerifyReleaseCertificate>("verifyReleaseCertificate") {
            group = "verification"
            description = "Checks the release APK is signed with the family-listed certificate"
            apkDir.set(variant.artifacts.get(SingleArtifact.APK))
            expectedSha256.set(expected)
            apksigner.set(
                androidComponents.sdkComponents.sdkDirectory.map { dir -> dir.file("build-tools/${android.buildToolsVersion}/apksigner") }
            )
        }
        // Every release build runs it: a bundle or an APK signed with the wrong key never leaves.
        tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }
            .configureEach { dependsOn(verify) }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.mlkit.document.scanner)
    implementation(libs.mlkit.text.recognition)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    // Instrumented tests only. Nothing here may reach a release: no matcher, mock or UI-test
    // library, because every dependency is one the release's licence list must never see.
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
