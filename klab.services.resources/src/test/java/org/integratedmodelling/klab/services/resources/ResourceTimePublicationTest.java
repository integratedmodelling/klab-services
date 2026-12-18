package org.integratedmodelling.klab.services.resources;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.api.services.runtime.extension.AdapterDescriptor;
import org.junit.jupiter.api.Test;

class ResourceTimePublicationTest {
  @Test void onlyAnOpenPhysicalRangeRequiresAnAvailabilityHook() {
    var descriptor = new AdapterDescriptor();
    var adapter = mock(Adapter.class);
    when(adapter.getAdapterInfo()).thenReturn(descriptor);
    var resource = new ResourceImpl();
    for (var geometry : new String[]{"S2", "t1{time=0}", "t1{ttype=physical,tstart=0,tend=1000}",
        "t1{ttype=logical,tstart=0}", "T1{ttype=grid,tstart=0,tunit=day,tpolicy=logical}"}) {
      resource.setGeometry(Geometry.create(geometry));
      ResourcesProvider.requirePublishableTime(resource, adapter);
    }
    resource.setGeometry(Geometry.create("T1{ttype=grid,tstart=0,tunit=day}"));
    assertThrows(KlabIllegalArgumentException.class, () -> ResourcesProvider.requirePublishableTime(resource, adapter));
    when(adapter.hasContextualizer()).thenReturn(true);
    assertThrows(KlabIllegalArgumentException.class, () -> ResourcesProvider.requirePublishableTime(resource, adapter));
    descriptor.setTemporalAvailability(true);
    ResourcesProvider.requirePublishableTime(resource, adapter);
    verify(adapter, never()).contextualize(any(), any(), any());
  }
}
