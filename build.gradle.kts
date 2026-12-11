import org.gradle.kotlin.dsl.implementation

plugins {
  id("uk.gov.justice.hmpps.gradle-spring-boot") version "11.1.2"
  kotlin("plugin.jpa") version "2.4.21"
  kotlin("plugin.spring") version "2.4.21"
}

// utils/CheckinNoteExportTool.kt has its own main(), so Spring Boot cannot infer this one.
springBoot {
  mainClass.set("uk.gov.justice.digital.hmpps.esupervisionapi.AppKt")
}

configurations {
  testImplementation { exclude(group = "org.junit.vintage") }
}

// The Boot BOM manages these at versions Snyk flags. Override ahead of the BOM until it catches up,
// then remove the override.
// Netty 4.2.20.Final: CVE-2026-147430, CVE-2026-147408, CVE-2026-147414 (netty-codec-http3) and
// CVE-2026-147412 (netty-codec-classes-quic), fixed in 4.2.22.Final.
extra["netty.version"] = "4.2.22.Final"
// OpenTelemetry API 1.65.0: CVE-2026-118259 (ReDoS), fixed in 1.67.0.
extra["opentelemetry.version"] = "1.67.0"

dependencies {
  implementation("uk.gov.justice.service.hmpps:hmpps-kotlin-spring-boot-starter:2.5.0")
  implementation("org.springframework.boot:spring-boot-starter-webflux")
  // Boot 4 decoupled WebClient autoconfiguration (WebClient.Builder) from webflux into its own module;
  // required for the outbound WebClients in WebClientConfiguration (hmpps-auth, ndelius, manage-users).
  implementation("org.springframework.boot:spring-boot-starter-webclient")
  // Keep in lockstep with springdoc-openapi-starter-common pulled by hmpps-kotlin-spring-boot-autoconfigure
  // (a lower webmvc-ui against a higher common causes a SpringDoc constructor mismatch at context load).
  // 3.0.x is the Spring Framework 7 / Boot 4 line; 2.8.x is Spring 6 and is binary-incompatible here.
  implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.0.3")
  // springdoc pulls the swagger-ui webjar, whose bundled DOMPurify carries its own CVEs.
  // The Boot BOM lags behind; 5.34.1 ships DOMPurify 3.4.17, which fixes CVE-2026-116802,
  // CVE-2026-116803 and CVE-2026-116804. Keep ahead of the BOM until it catches up, and keep
  // springdoc.swagger-ui.version in application.yml in lockstep with this pin.
  implementation("org.webjars:swagger-ui:5.34.1")
  implementation("org.springframework.boot:spring-boot-starter-oauth2-client")
  implementation("net.javacrumbs.shedlock:shedlock-spring:7.7.0")
  implementation("net.javacrumbs.shedlock:shedlock-provider-jdbc-template:7.7.0")
  implementation("uk.gov.justice.service.hmpps:hmpps-sqs-spring-boot-starter:7.4.0")
  implementation("uk.gov.justice.service.hmpps:hmpps-kotlin-spring-boot-autoconfigure:2.5.0")
  implementation("com.github.ben-manes.caffeine:caffeine")
  implementation("org.springframework.boot:spring-boot-starter-cache")

  // Resilience4j for circuit breakers and retry
  implementation("io.github.resilience4j:resilience4j-spring-boot4:2.4.0")
  implementation("org.springframework.boot:spring-boot-starter-aspectj")

  api("software.amazon.awssdk:s3")
  implementation("software.amazon.awssdk:s3:2.47.5")
  implementation("software.amazon.awssdk:sts:2.47.5")
  implementation("software.amazon.awssdk:rekognition:2.47.5")
  implementation("software.amazon.awssdk:netty-nio-client:2.47.5")

  implementation("org.jetbrains.kotlin:kotlin-reflect")
  implementation("org.springframework.boot:spring-boot-starter-data-jpa")
  implementation("uk.gov.service.notify:notifications-java-client:5.2.1-RELEASE")
  constraints {
    // notifications-java-client (up to 6.2.1) pulls org.json 20231013, vulnerable to CVE-2026-59171.
    implementation("org.json:json:20260814") {
      because("CVE-2026-59171: unbounded numeric string DoS in JSONTokener, fixed in 20260719")
    }
  }
  // The Boot BOM manages 42.7.14, which Snyk flags for CVE-2026-134841..134848 (disclosed 2026-11-23).
  // Pin ahead of the BOM until it catches up, then drop the version again.
  implementation("org.postgresql:postgresql:42.7.15")
  runtimeOnly("org.liquibase:liquibase-core")
  // Boot 4 extracted LiquibaseAutoConfiguration out of spring-boot-autoconfigure into this dedicated
  // module; without it migrations never run and Hibernate validates against an empty schema.
  runtimeOnly("org.springframework.boot:spring-boot-liquibase")
  implementation("com.googlecode.libphonenumber:libphonenumber:9.0.7")
  implementation("com.google.guava:guava:33.7.2-jre")

  developmentOnly("org.springframework.boot:spring-boot-devtools")

  testImplementation("uk.gov.justice.service.hmpps:hmpps-kotlin-spring-boot-starter-test:2.5.0")
  testImplementation("org.wiremock:wiremock-standalone:3.13.0")
  testImplementation("io.swagger.parser.v3:swagger-parser:2.1.29") {
    exclude(group = "io.swagger.core.v3")
  }

  implementation(platform("org.testcontainers:testcontainers-bom:2.0.5"))
  testImplementation("org.testcontainers:testcontainers-postgresql")
  // Version managed by the Spring Boot BOM (Boot 4 → JUnit 6 / platform 6.x); pinning it stale
  // misaligns the launcher against the jupiter engine and breaks test discovery.
  testImplementation("org.junit.platform:junit-platform-launcher")
  testImplementation("org.testcontainers:testcontainers-junit-jupiter")
  testImplementation("org.awaitility:awaitility")
}

kotlin {
  jvmToolchain(25)
}

// Project-specific OWASP suppressions, applied alongside the plugin-generated
// dps-gradle-spring-boot-suppressions.xml (which is regenerated on every build).
dependencyCheck {
  suppressionFiles.add("$projectDir/owasp-suppressions.xml")
}

tasks {
  withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
    compilerOptions.jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_25
    // Pin the Kotlin module name: it becomes the `$suffix` on JVM-mangled `internal`
    // members, which Jackson leaks into JSON (e.g. QuestionTemplateDto.policy ->
    // "policy$hmpps_esupervision_api"). Frozen so gradle-plugin bumps don't shift the
    // wire format and force lockstep frontend deploys. Remove once no `internal`
    // member is serialised (see the stable `policy` key on QuestionTemplateDto).
    compilerOptions.moduleName = "hmpps-esupervision-api"
  }
  withType<Test> {
    useJUnitPlatform()
    // Spring caches a context per distinct test configuration (each set of @MockitoBeans makes
    // another), and Gradle's default 512m test heap no longer holds them all: QuestionsIT's context
    // ran out of heap on main once the eligibility tests were added, depending on test order.
    maxHeapSize = "2g"
  }
}
