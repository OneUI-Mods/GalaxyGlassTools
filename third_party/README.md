# Dependency license inventory

`components.tsv` records each resolved runtime artifact (including transitives) and the compile-only Xposed API. The build compares it with Gradle's resolved artifact coordinates and fails for additions, removed dependencies, or changed versions until the inventory is reviewed. Full texts are packaged into the in-app license viewer.

Sources used for review:

- Maven POM license fields of the exact installed versions from Google Maven / Maven Central.
- Apache license: https://www.apache.org/licenses/LICENSE-2.0.txt
- FlatBuffers Java 23.5.26 uses the shared Apache-2.0.txt text. https://github.com/google/flatbuffers/tree/v23.5.26
- AndroidX requires ListenableFuture 1.0. Material Components requires Error Prone annotations 2.15.0.
- Xposed Runtime Kit 0.2.2 (MIT) https://github.com/Android-Mods-Tools/xposed-runtime-kit
- libxposed API 102: https://github.com/JingMatrix/libxposed-api (compile only).

The list concerns code distributed in the APK plus the repository's compile-only API. The APK excludes JUnit, the test-only org.json library and the original profile fixture. Build tools are also excluded.
