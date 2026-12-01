package org.integratedmodelling.klab.runtime.libraries;

import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction;
import org.integratedmodelling.klab.api.services.runtime.extension.Library;

@Library(name = "klab.grid", description = "Numeric grid operations")
public final class GridLibrary {
  private GridLibrary() {}

  @KlabFunction(name = "mean", description = "Pointwise mean of two FLOAT grids in the same unit", type = Artifact.Type.NUMBER)
  public static void mean(@KlabFunction.Input(name = "low") Storage.FloatScanner low,
                          @KlabFunction.Input(name = "high") Storage.FloatScanner high,
                          @KlabFunction.Output(name = "self") Storage.FloatScanner output) {
    while (output.hasNext()) output.add((low.get() + high.get()) * 0.5f);
  }
}
