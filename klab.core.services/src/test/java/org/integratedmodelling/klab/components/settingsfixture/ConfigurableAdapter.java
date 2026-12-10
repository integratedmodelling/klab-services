package org.integratedmodelling.klab.components.settingsfixture;

import java.util.Map;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.services.resources.adapters.ResourceAdapter;

@ResourceAdapter(name = "settingsfixture", version = "1.0.0", type = Artifact.Type.NUMBER, embeddable = true)
@ResourceAdapter.Settings({
    @ResourceAdapter.Setting(name = "Label", value = "Default name", type = Artifact.Type.TEXT),
    @ResourceAdapter.Setting(name = "Enabled", value = "true", type = Artifact.Type.BOOLEAN),
    @ResourceAdapter.Setting(name = "Scale", value = "1.5", type = Artifact.Type.NUMBER)
})
public class ConfigurableAdapter {

  @ResourceAdapter.Encoder
  public Map<String, Object> encode(
      @ResourceAdapter.Settings Map<String, Object> map,
      Parameters<String> urnParameters,
      @ResourceAdapter.Settings Parameters<String> settings) {
    if (!map.equals(settings) || urnParameters.containsKey("Enabled")) {
      throw new IllegalStateException("Expected an independent adapter settings snapshot");
    }
    return map;
  }

  @ResourceAdapter.Validator(phase = ResourceAdapter.Validator.LifecyclePhase.PrePublication)
  public boolean validate(@ResourceAdapter.Settings Map<String, Object> settings) {
    return (Boolean) settings.get("Enabled");
  }
}
