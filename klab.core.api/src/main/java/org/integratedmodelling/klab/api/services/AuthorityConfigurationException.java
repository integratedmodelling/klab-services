package org.integratedmodelling.klab.api.services;

import java.util.Objects;

/**
 * An authority provider's explicit rejection of a configuration. The reason and optional remedy
 * are safe for operator logs. Use provider-authored text and only values known to be public.
 * Never include credentials, configuration dumps, endpoint URLs, or upstream response text.
 */
public final class AuthorityConfigurationException extends IllegalArgumentException {
  private final String remedy;

  public AuthorityConfigurationException(String reason, String remedy) {
    super(logText(Objects.requireNonNull(reason)));
    this.remedy = remedy == null ? null : logText(remedy);
  }

  public String remedy() {
    return remedy;
  }

  private static String logText(String text) {
    var bounded = text.substring(0, Math.min(text.length(), 512));
    return bounded.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", " ");
  }
}
