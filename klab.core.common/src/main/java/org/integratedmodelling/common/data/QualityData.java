package org.integratedmodelling.common.data;

import java.util.*;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.common.data.Instance;

/** Versioned, non-numeric int states. Old readers reject intData with a non-null dataKey. */
public final class QualityData extends BaseDataImpl {
  public static final String TYPE = "@klab", BOOLEAN = "boolean/1", CONCEPT = "concept/1";
  public static final int MAX_TERMS = 4096, MAX_URN = 1024;
  private final Artifact.Type type;

  QualityData(Instance record, Collection<Notification> notifications) {
    super(record, notifications);
    var key = record.getDataKey();
    if (key.isEmpty() || key.size() > MAX_TERMS + 1)
      throw new IllegalArgumentException("Invalid remote quality dictionary size");
    String tag = null;
    var terms = new TreeMap<Integer,String>();
    for (var entry : key.entrySet()) {
      String name = entry.getKey().toString(), value = entry.getValue().toString();
      if (TYPE.equals(name)) {
        if (tag != null) throw new IllegalArgumentException("Duplicate quality type");
        tag = value;
      } else {
        int code = Integer.parseInt(name);
        if (code <= 0 || code >= key.size() || !name.equals(Integer.toString(code))
            || terms.put(code,checkUrn(value)) != null)
          throw new IllegalArgumentException("Invalid remote category code");
      }
    }
    if (BOOLEAN.equals(tag) && terms.isEmpty()) type = Artifact.Type.BOOLEAN;
    else if (CONCEPT.equals(tag) && new HashSet<>(terms.values()).size() == terms.size())
      type = Artifact.Type.CONCEPT;
    else throw new IllegalArgumentException("Invalid remote quality type or dictionary");
    int maximum = type == Artifact.Type.BOOLEAN ? 2 : terms.size();
    for (int code : record.getIntData())
      if (code < 0 || code > maximum) throw new IllegalArgumentException("Invalid remote quality value");
    setDataKey(Collections.unmodifiableMap(terms));
  }

  public static String checkUrn(String urn) {
    if (urn == null || urn.length() > MAX_URN || urn.isBlank() || urn.indexOf(':') <= 0
        || urn.endsWith(":") || urn.chars().anyMatch(Character::isISOControl))
      throw new IllegalArgumentException("Invalid remote concept URN");
    return urn;
  }

  public Artifact.Type type() { return type; }
  @Override public boolean hasStates() { return true; }
}
