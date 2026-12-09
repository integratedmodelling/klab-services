package org.integratedmodelling.klab.services.runtime.server.controllers;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Handles escaped twin IDs that must round-trip in a single URL path segment. */
final class TwinWebId {
  private TwinWebId() {}

  static String encode(String id) {
    return "~" + Base64.getUrlEncoder().withoutPadding().encodeToString(id.getBytes(StandardCharsets.UTF_8));
  }

  static String decode(String segment) {
    if (!segment.startsWith("~")) {
      return segment;
    }
    try {
      var encoded = segment.substring(1);
      var bytes = Base64.getUrlDecoder().decode(encoded);
      var id = new String(bytes, StandardCharsets.UTF_8);
      if (!id.isEmpty() && encode(id).equals(segment)) {
        return id;
      }
    } catch (IllegalArgumentException ignored) {
      // An invalid link has the same response as a missing twin.
    }
    throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Digital twin unavailable.");
  }
}
