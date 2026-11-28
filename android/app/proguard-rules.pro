# P3 — keep rules for R8 (release optimisation is on since P3, 28 Nov 2026).
#
# Three sets. What each is for, and what was MEASURED as against copied, is said beside it. The
# gate for any change here is a real scan on a device running the minified release build: JVM tests
# never execute R8's output, and ML Kit only fails at run time.

# 1. OUR OWN CODE, WHOLE. A deliberate first step, as 4Zones took it: nothing of ours is shrunk or
#    renamed, so R8 works on the libraries only. It is meant to be narrowed later. It is also what
#    protects the JNI bridge: libfourpdfs.so exports Java_uk_mr_1biz_fourpdfs_ScanPdf_version,
#    _describe and _buildPdf, names derived from uk.mr_biz.fourpdfs.ScanPdf and its three external
#    methods. Checked in mapping.txt on the P3 build: all 128 of our source classes map to
#    themselves, ScanPdf among them (the only renamed uk.mr_biz entries are lambdas R8 synthesised).
#    WHEN THIS IS NARROWED, ScanPdf and its native methods need a keep of their own.
-keep class uk.mr_biz.** { *; }

# 2. ANDROIDX'S EDGE-TO-EDGE COMPATIBILITY CLASSES KEEP THEIR NAMES. Proven on 4Zones 140: without
#    this R8 renames androidx.activity.EdgeToEdgeApi28/29 into anonymous classes in our dex, and
#    Play then reports "Your app uses deprecated APIs for edge-to-edge" against the app. Names
#    only; it costs nothing in DEX.
-keepnames class androidx.activity.EdgeToEdgeApi**

# 3. ML KIT. The first seven lines are 4Screenshots' block (its S18), copied: ML Kit wires its parts
#    together by reflection (component registrars named in manifest metadata, internal classes
#    looked up at run time), and several of its AARs ship no consumer rules at all. 4Screenshots
#    measured the failure on 10 October 2026: with R8 on and these missing, asking for a recogniser
#    threw a NullPointerException reading a field of com.google.mlkit.vision.text.internal.zzo.
#    4PDFs uses the same text-recognition artefact (com.google.mlkit:text-recognition 16.0.1, the
#    bundled Latin model), so the block applies as written.
#
#    com.google.mlkit.** also covers the document scanner's own package,
#    com.google.mlkit.vision.documentscanner.** — the client, the options, the result parcelables
#    and the delegate activity the merged manifest names.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_text_common.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_common.** { *; }
-keep class com.google.android.gms.internal.mlkit_common.** { *; }
-keep class com.google.android.odml.image.** { *; }
-keep class * implements com.google.firebase.components.ComponentRegistrar { *; }
-keep class com.google.firebase.components.** { *; }
-dontwarn com.google.mlkit.**

#    THE DOCUMENT SCANNER'S INTERNAL PACKAGE, which 4Screenshots does not have
#    (play-services-mlkit-document-scanner 16.0.0; 557 classes; its AAR ships NO proguard.txt).
#
#    SAID PLAINLY: THIS LINE IS INSURANCE, NOT A MEASURED NECESSITY. On 28 Nov 2026 the minified
#    build was run WITHOUT it (the seven lines above only) on the fourpdfs_shots_phone emulator, and
#    a camera scan and a gallery import both went end to end to a searchable PDF with nothing thrown.
#    So no crash is known that this line prevents. It is here because the package is the same kind
#    of generated code as the three internal packages above, with the same absence of consumer
#    rules, and one scan does not reach its every path (a failed module install, the error
#    results). If it is ever removed to save DEX, that is the run to repeat first.
-keep class com.google.android.gms.internal.mlkit_vision_document_scanner.** { *; }

#    NOT kept here, and measured working: the bundled recogniser's own internals
#    (com.google.android.gms.internal.mlkit_vision_text_bundled_common.**,
#    com.google.android.libraries.vision.visionkit.pipeline.**). Their AAR
#    (text-recognition-bundled-common 17.0.0) does ship consumer rules — proto fields and native
#    method names — and mlkit common 18.11.0 ships the @UsedByNative ones.
