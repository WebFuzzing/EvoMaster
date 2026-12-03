package org.evomaster.core.utils

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper

object JsonSupport {

    /**
      GSON does not follow standard for JSON.
      Should not be used for validation.
      https://stackoverflow.com/questions/43233898/how-to-check-if-json-is-valid-in-java-using-gson

      So, we must use Jackson. But, default Jackson is problematic as well.
      We need to make sure we use an instance with the right configurations.

      Note: this is thread-safe
     */
    val JACKSON : ObjectMapper  = ObjectMapper()
        //also Jackson by default is happy to accept garbage :(
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
}