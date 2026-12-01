package org.integratedmodelling.klab.runtime.storage;

import java.net.URI;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.services.base.BaseService;
import software.amazon.awssdk.auth.credentials.*;

/** Configuration snapshot for one open twin. Contains no secret key material. */
record SparkPilotSettings(boolean pilot, boolean write, URI namespace, String endpoint,
                         String region, String credential, String master, String sparkHome,
                         String javaHome, String driverHost) {
  static SparkPilotSettings from(Settings settings) {
    synchronized (settings) {
      String uri = string(settings, Setting.SILO_NAMESPACE, System.getProperty("klab.storage.shared.uri",""));
      URI location = uri.isBlank() ? null : URI.create(uri);
      boolean pilot = Boolean.TRUE.equals(settings.get(Setting.SPARK_PILOT_ENABLED, Boolean.class));
      boolean write = settings.isSet(Setting.SILO_SHARED_WRITES)
          ? Boolean.TRUE.equals(settings.get(Setting.SILO_SHARED_WRITES, Boolean.class))
          : StorageManagerImpl.sharedWrites(location);
      if ((pilot || write) && location == null)
        throw new IllegalStateException("Configure the SILO namespace before enabling shared storage");
      boolean s3 = location != null && "s3".equals(location.getScheme());
      if (pilot && !s3) throw new IllegalStateException("Spark pilot requires an S3 namespace");
      if (!s3) return new SparkPilotSettings(false,write,location,"","","","","","","");

      String regionFallback = settings.isSet(Setting.SILO_NAMESPACE) ? "us-east-1" : "";
      String region = string(settings,Setting.SILO_REGION,System.getProperty("klab.storage.s3.region",regionFallback));
      return new SparkPilotSettings(pilot,write || pilot,location,
          string(settings,Setting.SILO_ENDPOINT,System.getProperty("klab.storage.s3.endpoint","")),
          region, string(settings,Setting.SILO_CREDENTIAL,""),
          pilot ? settings.get(Setting.SPARK_MASTER,String.class).trim() : "",
          pilot ? string(settings,Setting.SPARK_HOME_DIRECTORY,System.getenv("SPARK_HOME")) : "",
          pilot ? string(settings,Setting.SPARK_JAVA_HOME,System.getenv("SPARK_JAVA_HOME")) : "",
          pilot ? string(settings,Setting.SPARK_DRIVER_HOST,"") : "");
    }
  }

  private static String string(Settings settings, Setting name, String fallback) {
    return settings.isSet(name) ? settings.get(name,String.class).trim() : fallback == null ? "" : fallback;
  }

  AwsCredentialsProvider credentials(BaseService service) {
    if (credential.isBlank()) return DefaultCredentialsProvider.builder().build();
    if (endpoint.isBlank()) throw new IllegalStateException("A SILO vault credential requires its destination endpoint");
    var keys = service.credentialVault().resolveNamed(credential,endpoint,service.serviceScope());
    if (!"s3".equals(keys.getScheme())) throw new IllegalStateException("Select an S3 credential set");
    var p = keys.getParameters();
    String token = p.get("sessionToken");
    return StaticCredentialsProvider.create(token == null || token.isBlank()
        ? AwsBasicCredentials.create(p.get("accessKey"),p.get("secretKey"))
        : AwsSessionCredentials.create(p.get("accessKey"),p.get("secretKey"),token));
  }
}
