package org.integratedmodelling.klab.api.services;

/**
 * An embedded authority whose interpretations depend on the ontology being built. Preparation
 * supplies stable lexical identities during declaration staging. Validation runs with the owning
 * Reasoner after its OWL declarations are installed, before any candidate is admitted. A restored
 * bridge goes through the same validation. The Reasoner and its proof belong to this bridge only.
 */
public interface WorldviewBoundAuthority extends Authority {
  String prepareConfiguration(ConfigurationRequest request);
  void validateConfiguration(String configurationId, Reasoner reasoner);

  static String prepare(Authority provider, ConfigurationRequest request) {
    return provider instanceof WorldviewBoundAuthority bound
        ? bound.prepareConfiguration(request) : provider.configure(request);
  }

  static void validate(Authority provider, String configurationId, Reasoner reasoner) {
    if (provider instanceof WorldviewBoundAuthority bound)
      bound.validateConfiguration(configurationId, reasoner);
  }
}
