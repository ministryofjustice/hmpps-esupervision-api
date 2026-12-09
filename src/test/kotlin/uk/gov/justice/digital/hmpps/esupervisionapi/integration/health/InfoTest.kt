package uk.gov.justice.digital.hmpps.esupervisionapi.integration.health

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import uk.gov.justice.digital.hmpps.esupervisionapi.integration.IntegrationTestBase
import java.time.LocalDate

class InfoTest : IntegrationTestBase() {

  @Test
  fun `Info page is accessible`() {
    webTestClient.get()
      .uri("/info")
      .exchange()
      .expectStatus()
      .isOk
      .expectBody()
      .jsonPath("build.name").isEqualTo("hmpps-esupervision-api")
  }

  @Test
  fun `Info page reports version`() {
    webTestClient.get().uri("/info")
      .exchange()
      .expectStatus().isOk
      .expectBody().jsonPath("build.version").value<String> {
        // The pipeline stamps the version with a date (e.g. 2026-12-08.2510.85a3f8a) that needn't be
        // the day the tests run, so only check it starts with a valid date.
        assertThat(it).matches("""\d{4}-\d{2}-\d{2}(\..+)?""")
        LocalDate.parse(it.substringBefore('.'))
      }
  }
}
