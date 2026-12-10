package org.integratedmodelling.klab.services.application.security;

import jakarta.servlet.http.HttpServletRequest;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.HexFormat;

public final class FederationCertificates {
  private FederationCertificates() {}
  public static String fingerprint(HttpServletRequest request) {
    if (!request.isSecure() || !(request.getAttribute("jakarta.servlet.request.X509Certificate") instanceof X509Certificate[] chain)
        || chain.length == 0) return null;
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded())); }
    catch (java.security.GeneralSecurityException invalid) { return null; }
  }
}
