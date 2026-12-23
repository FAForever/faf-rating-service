import com.adarshr.gradle.testlogger.theme.ThemeType
import io.quarkus.gradle.tasks.QuarkusDev
import net.ltgt.gradle.errorprone.errorprone
import net.ltgt.gradle.nullaway.nullaway

plugins {
    java
    alias(libs.plugins.quarkus)
    alias(libs.plugins.errorprone)
    alias(libs.plugins.nullaway)
    alias(libs.plugins.test.logger)
}

group = "com.faforever.server"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
    mavenLocal()
}

val mockitoAgent = configurations.create("mockitoAgent")

dependencies {
    errorprone(libs.nullaway)
    errorprone(libs.errorprone.core)

    implementation(enforcedPlatform(libs.quarkus.bom))
    annotationProcessor(enforcedPlatform(libs.quarkus.bom))
    implementation(libs.quarkus.container.image.docker)
    implementation(libs.quarkus.messaging.rabbitmq)
    implementation(libs.quarkus.config.yaml)
    implementation(libs.quarkus.jdbc.mariadb)
    implementation(libs.quarkus.cache)
    implementation(libs.quarkus.jackson)
    implementation(libs.quarkus.hibernate.orm)
    implementation(libs.quarkus.data.processor)
    implementation(libs.quarkus.arc)
    implementation(libs.quarkus.logging.json)
    implementation(libs.quarkus.micrometer.registry.prometheus)
    implementation(libs.quarkus.smallrye.health)
    implementation(libs.micrometer.java21)
    implementation(libs.jskills)

    implementation(libs.jakarta.data.api)
    annotationProcessor(libs.quarkus.data.processor)

    implementation(libs.lombok)
    annotationProcessor(libs.lombok)

    mockitoAgent(enforcedPlatform(libs.quarkus.bom))
    mockitoAgent(libs.mockito.core) {
        isTransitive = false
    }
    testImplementation(libs.quarkus.junit)
    testImplementation(libs.quarkus.junit.component)
    testImplementation(libs.quarkus.junit.mockito)
    testImplementation(libs.hamcrest)
    testImplementation(libs.jsonassert)
    testImplementation(libs.testcontainers)
}

testlogger {
    theme = ThemeType.STANDARD_PARALLEL
    showFullStackTraces = false
    showPassed = false
    showStandardStreams = false
}

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

nullaway {
    jspecifyMode = true
    onlyNullMarked = true
}

tasks.withType<Test> {
    // The integration tests need Docker for Dev Services; leave them out with -PskipIntegrationTests
    val skipIntegrationTests = providers.gradleProperty("skipIntegrationTests").isPresent
    useJUnitPlatform {
        if (skipIntegrationTests) {
            excludeTags("integration")
        }
    }
    systemProperty("java.util.logging.manager", "org.jboss.logmanager.LogManager")
    val agentPath = mockitoAgent.asPath
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-javaagent:$agentPath") })
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.compilerArgs.add("-parameters")
    options.errorprone {
        disableAllChecks = true
        nullaway {
            error()
            assertsEnabled = true
            treatGeneratedAsUnannotated = true
            excludedFieldAnnotations.add("io.quarkus.test.InjectMock")
            excludedFieldAnnotations.add("io.quarkus.test.junit.mockito.InjectSpy")
        }
    }
}

tasks.withType<QuarkusDev> {
    notCompatibleWithConfigurationCache("Access disallowed types")
    // Dev mode uses the gitops-stack Tilt services by default. Switch to Dev Services containers with
    // ./gradlew quarkusDev -Dquarkus.profile=dev,devservices
    jvmArguments.add(
        providers.systemProperty("quarkus.profile")
            .orElse("dev,tiltservices")
            .map { "-Dquarkus.profile=$it" })
}
