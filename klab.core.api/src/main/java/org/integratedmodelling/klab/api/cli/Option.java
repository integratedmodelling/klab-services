package org.integratedmodelling.klab.api.cli;

public class Option {
  private final String name;
  private final String shortName;
  private final String shortDescription;
  private final String longDescription;
  private final boolean hasValue;
  private final Object defaultValue;
  private final Class<?> valueClass;
  private final boolean inherited;

  public Option(
      String name,
      String shortName,
      String description,
      String shortDescription,
      Class<?> valueClass,
      Object defaultValue) {
    this(name, shortName, description, shortDescription, valueClass, defaultValue, false);
  }

  Option(String name, String shortName, String description, String shortDescription,
      Class<?> valueClass, Object defaultValue, boolean inherited) {
    this.inherited = inherited;
    this.name = name;
    this.shortName = shortName;
    this.shortDescription = shortDescription;
    this.longDescription = description;
    this.hasValue = valueClass != null && valueClass != Void.class;
    this.valueClass = valueClass;
    this.defaultValue = defaultValue;
  }

  public boolean isInherited() {
    return inherited;
  }

  public String getName() {
    return name;
  }

  public String getShortName() { return shortName; }

  public String getShortDescription() {
    return shortDescription;
  }

  public String getLongDescription() {
    return longDescription;
  }

  public String getDescription() {
    return shortDescription;
  }

  public boolean hasValue() {
    return hasValue;
  }

  public boolean isHasValue() {
    return hasValue;
  }

  public Object getDefaultValue() {
    return defaultValue;
  }

  public Class<?> getValueClass() {
    return valueClass;
  }
}
