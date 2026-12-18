plugins {
    // Match the compiler and PSI used by Detekt 1.23.8, not the analyzed project's Kotlin plugin.
    kotlin("jvm") version "2.0.21"
    `java-library`
    `maven-publish`
    `signing`
}

group = "io.agodadev"
// version will be taken from build parameters

description = "Agoda's opinionated Kotlin code quality tools based on experience at scale"

java {
    withJavadocJar()
    withSourcesJar()
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))  // To be compatible with lib consumers
    }
}

repositories {
    mavenCentral()
    maven {
        url = uri(layout.buildDirectory.dir("staging-deploy").get().asFile.toString())
    }
}

val detektVersion = "1.23.8"
val legacyKtlintCore = "com.pinterest.ktlint:ktlint-core:0.48.2"

dependencies {
    compileOnly("io.gitlab.arturbosch.detekt:detekt-api:$detektVersion")
    compileOnly(legacyKtlintCore)

    testImplementation(kotlin("test-junit5"))
    testImplementation("io.gitlab.arturbosch.detekt:detekt-test:$detektVersion")
    testImplementation(legacyKtlintCore)
    testImplementation("org.slf4j:slf4j-api:2.0.17")
    testImplementation("io.github.microutils:kotlin-logging:3.0.5")
    testImplementation("io.ktor:ktor-server-core:2.3.13")
    testImplementation("jakarta.servlet:jakarta.servlet-api:6.0.0")
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.assertj:assertj-core:3.24.2")
    testImplementation("jakarta.validation:jakarta.validation-api:3.0.2")
    testImplementation("io.ktor:ktor-server-core:2.3.13")
    testImplementation("org.springframework:spring-web:6.1.21")
    testImplementation("org.springframework:spring-context:6.1.21")
}

tasks.test {
    useJUnitPlatform()
}

tasks.named<Jar>("jar") {
    archiveBaseName.set("agoda-kraft")
}

tasks.named<Jar>("javadocJar") {
    archiveBaseName.set("agoda-kraft")
}

tasks.named<Jar>("sourcesJar") {
    archiveBaseName.set("agoda-kraft")
}

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            artifactId = "agoda-kraft"
            from(components["java"])
            artifact(layout.projectDirectory.file("kraft-defaults.yml").asFile) {
                classifier = "defaults"
                extension = "yml"
            }
            pom {
                name.set("agoda-kraft")
                description.set(project.description)
                url.set("https://github.com/agoda-com/agoda-kraft")
                licenses {
                    license {
                        name.set("The Apache License, Version 2.0")
                        url.set("http://www.apache.org/licenses/LICENSE-2.0.txt")
                    }
                }
                developers {
                    developer {
                        id.set("agoda")
                        name.set("Agoda")
                        email.set("opensource@agoda.com")
                    }
                }
                scm {
                    connection.set("scm:git:git://github.com/agoda-com/agoda-kraft.git")
                    developerConnection.set("scm:git:ssh://github.com/agoda-com/agoda-kraft.git")
                    url.set("https://github.com/agoda-com/agoda-kraft/tree/main")
                }
            }
        }
    }
    repositories {
        maven {
            url = uri(layout.buildDirectory.dir("staging-deploy").get().asFile.toString())
        }
    }
}
