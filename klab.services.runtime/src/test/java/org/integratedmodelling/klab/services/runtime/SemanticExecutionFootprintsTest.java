package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.runtime.libraries.NativeTestFixtures;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.junit.jupiter.api.Test;

class SemanticExecutionFootprintsTest {
  public static class OtherMeasurements {
    public static void measure(@KlabFunction.Output(name = "self") Storage.Scanner output,
        ContextScope scope) {}
    public static void projectmax(@KlabFunction.Input(name = "measurements") MemberQualityCollection input,
        @KlabFunction.Output(name = "self") Storage.Scanner output,
        Scheduler.Event event, ContextScope scope) {}
  }

  @Test void projectionRequiresExactCoreImplementationAndDeclaredTypedPort() throws Exception {
    var method = NativeTestFixtures.class.getMethod("projectmax", MemberQualityCollection.class,
        Storage.Scanner.class, Scheduler.Event.class, ContextScope.class);
    var other = OtherMeasurements.class.getMethod("projectmax", method.getParameterTypes());
    var measurement = NativeTestFixtures.class.getMethod("measure", Storage.Scanner.class, ContextScope.class);
    var call = mock(ServiceCall.class);
    var scope = mock(ServiceContextScope.class);
    when(call.getUrn()).thenReturn("klab.tests.fixtures.projectmax");
    assertTrue(SemanticExecutionFootprints.function(null, method, null, call, scope));
    assertTrue(MemberQualityConsumerSupport.supports(method, "measurements"));
    assertFalse(MemberQualityConsumerSupport.supports(method, "other"));
    assertFalse(SemanticExecutionFootprints.function(null, other, null, call, scope));
    assertFalse(SemanticExecutionFootprints.function(null, measurement, null, call, scope));
    when(call.getUrn()).thenReturn("klab.tests.fixtures.measure");
    assertFalse(SemanticExecutionFootprints.function(null, method, null, call, scope));
  }

  @Test void measurementRequiresExactCoreImplementationAndCall() throws Exception {
    var method = NativeTestFixtures.class.getMethod("measure", Storage.Scanner.class, ContextScope.class);
    var other = OtherMeasurements.class.getMethod("measure", method.getParameterTypes());
    var classifier = NativeTestFixtures.class.getMethod("classify",
        org.integratedmodelling.klab.api.knowledge.Observable.class, ContextScope.class, ServiceCall.class);
    var call = mock(ServiceCall.class);
    var scope = mock(ServiceContextScope.class);
    when(call.getUrn()).thenReturn("klab.tests.fixtures.measure");
    assertTrue(SemanticExecutionFootprints.function(null, method, null, call, scope));
    assertFalse(SemanticExecutionFootprints.function(null, other, null, call, scope));
    assertFalse(SemanticExecutionFootprints.function(null, classifier, null, call, scope));
    when(call.getUrn()).thenReturn("klab.tests.fixtures.empty");
    assertFalse(SemanticExecutionFootprints.function(null, method, null, call, scope));
  }

  public static class OtherFixed {
    public static void fixed(org.integratedmodelling.klab.api.data.Data.Builder builder,
        org.integratedmodelling.klab.api.geometry.Geometry geometry,
        org.integratedmodelling.klab.api.knowledge.Observable observable,
        org.integratedmodelling.klab.api.scope.ContextScope scope, ServiceCall call) {}
  }

  @Test void fixedFixtureFootprintRequiresExactCoreMethodAndFunctionBinding() throws Exception {
    var parameters = new Class<?>[] {org.integratedmodelling.klab.api.data.Data.Builder.class,
        org.integratedmodelling.klab.api.geometry.Geometry.class,
        org.integratedmodelling.klab.api.knowledge.Observable.class,
        org.integratedmodelling.klab.api.scope.ContextScope.class, ServiceCall.class};
    var actual = org.integratedmodelling.klab.runtime.libraries.NativeTestFixtures.class.getMethod("fixed", parameters);
    var call = mock(org.integratedmodelling.klab.api.lang.ServiceCall.class);
    when(call.getUrn()).thenReturn("klab.tests.fixtures.fixed");
    var scope = mock(org.integratedmodelling.klab.services.scopes.ServiceContextScope.class);
    assertTrue(SemanticExecutionFootprints.function(null, actual, null, call, scope));
    assertFalse(SemanticExecutionFootprints.function(null, OtherFixed.class.getMethod("fixed", parameters), null, call, scope));
    when(call.getUrn()).thenReturn("klab.tests.fixtures.empty");
    assertFalse(SemanticExecutionFootprints.function(null, actual, null, call, scope));
  }

  public static class AuditedBase {
    public void encode() {}
    public static void category() {}
  }
  public static class UnreviewedOverride extends AuditedBase {
    @Override public void encode() { throw new IllegalStateException("unreviewed dispatch"); }
  }

  @Test void inheritedMethodOnSubclassReceiverCannotReuseDeclaringClassAttestation() throws Exception {
    var implementation = new ComponentRegistry.ServiceImplementation();
    implementation.method = AuditedBase.class.getMethod("encode");
    implementation.mainClassInstance = new AuditedBase();
    assertTrue(SemanticExecutionFootprints.exactReceiver(implementation));
    implementation.mainClassInstance = new UnreviewedOverride();
    assertFalse(SemanticExecutionFootprints.exactReceiver(implementation),
        "Method.invoke dispatches the overriding receiver even when Method declares the base class");
  }

  @Test void deferredOrUnknownReceiverCannotClaimActualExecutionFootprint() throws Exception {
    var implementation = new ComponentRegistry.ServiceImplementation();
    implementation.method = AuditedBase.class.getMethod("encode");
    implementation.constructor = AuditedBase.class.getConstructor();
    assertFalse(SemanticExecutionFootprints.exactReceiver(implementation));
    implementation.method = AuditedBase.class.getMethod("category");
    assertTrue(SemanticExecutionFootprints.exactReceiver(implementation), "A static Method has no virtual receiver dispatch");
  }
  @Test void cessationFixtureRequiresItsExactImplementationAndLiteralInputId() throws Exception {
    var scope = mock(org.integratedmodelling.klab.services.scopes.ServiceContextScope.class);
    var call = mock(org.integratedmodelling.klab.api.lang.ServiceCall.class);
    var parameters = org.integratedmodelling.klab.api.collections.Parameters.<String>create();
    when(call.getParameters()).thenReturn(parameters);
    when(call.getUrn()).thenReturn("klab.tests.fixtures.ceaseid");
    var method = org.integratedmodelling.klab.runtime.libraries.NativeTestFixtures.class.getMethod(
        "ceaseById", org.integratedmodelling.klab.api.data.Data.Builder.class,
        org.integratedmodelling.klab.api.scope.ContextScope.class,
        org.integratedmodelling.klab.api.lang.ServiceCall.class);
    assertFalse(SemanticExecutionFootprints.function(null, method, null, call, scope));
    parameters.put("target", -1L);
    assertFalse(SemanticExecutionFootprints.function(null, method, null, call, scope));
    parameters.put("target", 42L);
    assertTrue(SemanticExecutionFootprints.function(null, method, null, call, scope));
    when(call.getUrn()).thenReturn("different.implementation");
    assertFalse(SemanticExecutionFootprints.function(null, method, null, call, scope));
  }

  public static class OtherCease {
    public static void cease(org.integratedmodelling.klab.api.data.Data.Builder builder,
        @org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction.Input(name="target",type=org.integratedmodelling.klab.api.knowledge.Artifact.Type.OBJECT)
        org.integratedmodelling.klab.api.knowledge.observation.Observation target,
        org.integratedmodelling.klab.api.scope.ContextScope scope) {}
  }
  @Test void cessationFootprintRequiresExactCoreImplementationAndDeclaredInput() throws Exception {
    var parameters=new Class<?>[]{org.integratedmodelling.klab.api.data.Data.Builder.class,org.integratedmodelling.klab.api.knowledge.observation.Observation.class,org.integratedmodelling.klab.api.scope.ContextScope.class};
    var actual=org.integratedmodelling.klab.runtime.libraries.NativeTestFixtures.class.getMethod("cease",parameters);
    var call=mock(org.integratedmodelling.klab.api.lang.ServiceCall.class);when(call.getUrn()).thenReturn("klab.tests.fixtures.cease");var scope=mock(org.integratedmodelling.klab.services.scopes.ServiceContextScope.class);
    assertTrue(SemanticExecutionFootprints.function(null,actual,null,call,scope));
    assertFalse(SemanticExecutionFootprints.function(null,OtherCease.class.getMethod("cease",parameters),null,call,scope));
    when(call.getUrn()).thenReturn("klab.tests.fixtures.empty");assertFalse(SemanticExecutionFootprints.function(null,actual,null,call,scope));
  }
}
