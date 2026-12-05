plugins { kotlin("jvm") version "2.4.21"; application }
dependencies {
    implementation("com.google.ai.edge.litertlm:litertlm-jvm:0.20.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
}
kotlin { jvmToolchain(21) }
application { mainClass.set("MainKt") }
