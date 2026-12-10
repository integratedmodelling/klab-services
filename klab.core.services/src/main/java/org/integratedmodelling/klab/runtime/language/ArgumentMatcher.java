package org.integratedmodelling.klab.runtime.language;

import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.collections.impl.ParametersImpl;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.mediation.classification.DataKey;
import org.integratedmodelling.klab.api.data.mediation.classification.LookupTable;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Scale;
import org.integratedmodelling.klab.api.knowledge.observation.scale.space.Space;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.lang.ServiceInfo;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Scanner;

/** k.LAB-aware argument matching functions. */
public class ArgumentMatcher {

  /**
   * Freeform matching between unnamed parameters and the method's arguments. Any Parameters matches
   * the call's own. The passed args may not be PODs and this method should only be used within the
   * same VM.
   *
   * @param parameterTypes
   * @param call
   * @param scope
   * @return
   */
  public static Object[] matchParametersFreeform(
      ServiceInfo descriptor,
      Class<?>[] parameterTypes,
      ServiceCall call,
      Scope scope,
      Object... furtherArgs) {
    List<Object> payload = new ArrayList<>(call.getParameters().getUnnamedArguments());
    payload.add(call);
    payload.add(scope);
    boolean needsDataKey = false;

    /* check what we need and how the method's needs map to sharding, geometry and storage.
     */
    for (var parameterType : parameterTypes) {
      if (Storage.Scanner.class.isAssignableFrom(parameterType)) {

        // first check if we have a scanner in the additional args. If so, check for adaptation
        var scannerArgument = findArgument(Storage.Scanner.class, furtherArgs);
        if (scannerArgument != null) {
          if (parameterType.isAssignableFrom(scannerArgument.getClass())) {
            payload.add(scannerArgument);
          } else {
            if (!canAdaptScanner(scannerArgument, parameterType)) return null;
            payload.add(ScannerAdapters.adaptType(scannerArgument,
                (Class<? extends Storage.Scanner>) parameterType));
          }

        } else {
          var observationArgument = findArgument(Observation.class, furtherArgs);

          // if not, we may be able to provide an observation-wide scanner as long as we have a
          // workable geometry.
          if (observationArgument != null
              && observationArgument.getObservable().is(SemanticType.QUALITY)
              && scope instanceof ContextScope contextScope) {
            var source = org.integratedmodelling.klab.runtime.storage.StorageReads.source(observationArgument, contextScope);
            var storage = contextScope.getDigitalTwin().getStorageManager().getStorage(source);
            var nativeType = storage.getNativeShardingStrategy().getDataType();
            try {
              org.integratedmodelling.klab.api.data.StorageScan.operation(nativeType,
                  org.integratedmodelling.klab.api.data.StorageScan.type(parameterType.asSubclass(Storage.Scanner.class), nativeType),
                  org.integratedmodelling.klab.api.data.StorageScan.Precision.ALLOW_FLOAT_NARROWING);
            } catch (IllegalArgumentException | UnsupportedOperationException mismatch) { return null; }
            var resources = findArgument(ScanResources.class, furtherArgs);
            if (resources == null)
              throw new IllegalStateException("Observation scanner binding requires invocation-owned resources");
            var strategy = descriptor.getShardingStrategy();
            var curve = strategy == null ? org.integratedmodelling.klab.api.data.Data.FillCurve.UNSPECIFIED : strategy.getCurve();
            var session = resources.add(org.integratedmodelling.klab.runtime.storage.StorageReads.open(
                observationArgument, contextScope, findArgument(Scheduler.Event.class, furtherArgs), curve,
                parameterType.asSubclass(Storage.Scanner.class)));
            payload.add(session.scanners().getFirst());
          }
        }
      } else if (parameterType == DataKey.class) {
        needsDataKey = true;
      } else if (Resource.class.isAssignableFrom(parameterType)) {

      } else if (Geometry.class.isAssignableFrom(parameterType)) {

      } else if (Data.Builder.class.isAssignableFrom(parameterType)) {

      } else if (Data.class.isAssignableFrom(parameterType)) {

      } else if (ServiceCall.class.isAssignableFrom(parameterType)) {

      } else if (Parameters.class.isAssignableFrom(parameterType)) {
        var parameters = findArgument(Parameters.class, furtherArgs);
        if (parameters != null) payload.add(parameters);
      } else if (Observable.class.isAssignableFrom(parameterType)) {

        var observable = findArgument(Observable.class, furtherArgs);
        if (observable == null) {

          var observation = findArgument(Observation.class, furtherArgs);
          if (observation == null) {
            return null;
          }
          payload.add(observation.getObservable());
        }

      } else if (Observation.class.isAssignableFrom(parameterType)) {
        var observation = findArgument(Observation.class, furtherArgs);
        if (observation == null) {
          return null;
        }
        payload.add(observation);
      } else if (RuntimeAsset.class.equals(parameterType)) {
        // check for generic RuntimeAsset is strict and comes after all specific ones
        var runtimeAsset = findArgument(RuntimeAsset.class, furtherArgs);
        if (runtimeAsset == null) {
          return null;
        }
        payload.add(runtimeAsset);
      }
    }

    if (needsDataKey) {
      // The key describes the selected scan. Its position in the Java signature is immaterial.
      var scanner = findArgument(Storage.KeyScanner.class, payload.toArray());
      var key = scanner == null ? null : scanner.key();
      if (key == null) return null;
      payload.add(key);
    }
    if (scope instanceof ServiceUserScope serviceUserScope) {
      // add the service and the user identity
      payload.add(serviceUserScope.getService());
      payload.add(serviceUserScope.getUser());
    }
    if (!call.getParameters().isEmpty()) {
      payload.add(call.getParameters());
    }
    var args = Utils.Collections.matchArguments(parameterTypes, payload.toArray());
    if (args == null && !payload.isEmpty()) {
      return null;
    }
    return args;
  }

  private static <T> T findArgument(Class<T> scannerClass, Object[] furtherArgs) {
    if (furtherArgs != null) {
      for (var arg : furtherArgs) {
        if (arg != null && scannerClass.isAssignableFrom(arg.getClass())) {
          return scannerClass.cast(arg);
        }
      }
    }
    return null;
  }

  private static boolean canAdaptScanner(Storage.Scanner scanner, Class<?> requiredType) {
    return requiredType.isInstance(scanner)
        || scanner instanceof Storage.FloatScanner && requiredType == Storage.DoubleScanner.class
        || scanner instanceof Storage.DoubleScanner && requiredType == Storage.FloatScanner.class;
  }

  /**
   * Painful argument matcher for method using or inferring all possible arguments. Scanners come
   * through the data builder.
   *
   * <p>TODO this should be a back-end for matchParametersFreeform.
   *
   * @param method
   * @param resource
   * @param geometry
   * @param builder
   * @param observation
   * @param observable
   * @param urn
   * @param urnParameters
   * @param serviceCall // * @param storage
   * @param expression
   * @param lookupTable
   * @param schedulerEvent
   * @param scope
   * @return
   */
  public static List<Object> matchArguments(
      Method method,
      Resource resource,
      Geometry geometry,
      Data.Builder builder,
      Observation observation,
      Observable observable,
      Urn urn,
      Parameters<String> urnParameters,
      ServiceCall serviceCall,
      Storage.Scanner scanner,
      Expression expression,
      LookupTable lookupTable,
      Data inputData,
      Scheduler.Event schedulerEvent,
      boolean[] settingsParameters,
      Map<String, Object> settings,
      Scope scope) {
    List<Object> runArguments = new ArrayList<>();
    DigitalTwin digitalTwin = null;
    if (scope instanceof ContextScope contextScope) {
      digitalTwin = contextScope.getDigitalTwin();
    }
    Scale scale = geometry instanceof Scale scale1 ? scale1 : null;

    // TODO HERE match inputs to scanners through the data builder

    if (method != null) {
      var parameterTypes = method.getParameterTypes();
      for (int i = 0; i < parameterTypes.length; i++) {
        var argument = parameterTypes[i];
        if (settingsParameters != null && settingsParameters[i]) {
          runArguments.add(argument == Parameters.class ? new ParametersImpl<>(settings) : settings);
        } else if (ContextScope.class.isAssignableFrom(argument)) {
          // TODO consider wrapping into read-only delegating wrappers
          runArguments.add(scope);
        } else if (Scope.class.isAssignableFrom(argument)) {
          runArguments.add(scope);
        } else if (Observation.class.isAssignableFrom(argument)) {
          runArguments.add(observation);
        } else if (Data.Builder.class.isAssignableFrom(argument)) {
          runArguments.add(builder);
        } else if (Data.class.isAssignableFrom(argument)) {
          runArguments.add(inputData);
        } else if (ServiceCall.class.isAssignableFrom(argument)) {
          runArguments.add(serviceCall);
        } else if (Parameters.class.isAssignableFrom(argument)) {
          runArguments.add(urnParameters);
        } else if (Storage.Shard.class.isAssignableFrom(argument)) {
          runArguments.add(scanner == null ? null : scanner.shard());
        } else if (Storage.Scanner.class.isAssignableFrom(argument)) {
          if (scanner == null && builder != null && resource != null
              && resource.getType() == org.integratedmodelling.klab.api.knowledge.Artifact.Type.OBJECT
              && java.util.Arrays.stream(method.getParameterTypes()).anyMatch(Data.Builder.class::isAssignableFrom)) {
            // A polymorphic resource encoder can receive its object builder or its numeric scanner.
            runArguments.add(null);
          } else {
            runArguments.add(ScannerAdapters.adaptType(
                java.util.Objects.requireNonNull(scanner, "Adapter requires a writable output scanner"),
                argument.asSubclass(Storage.Scanner.class)));
          }
        } else if (Scale.class.isAssignableFrom(argument)) {
          if (scale == null && geometry != null) {
            scale = GeometryRepository.INSTANCE.scale(geometry);
          }
          runArguments.add(scale);
        } else if (Geometry.class.isAssignableFrom(argument)) {
          runArguments.add(geometry);
        } else if (Observable.class.isAssignableFrom(argument)) {
          runArguments.add(observable);
        } else if (Space.class.isAssignableFrom(argument)) {
          if (scale == null && geometry != null) {
            scale = GeometryRepository.INSTANCE.scale(geometry);
          }
          runArguments.add(scale == null ? null : scale.getSpace());
        } else if (Time.class.isAssignableFrom(argument)) {
          if (schedulerEvent != null) {
            runArguments.add(schedulerEvent.getTime());
          } else if (scale == null && geometry != null) {
            scale = GeometryRepository.INSTANCE.scale(geometry);
          }
          runArguments.add(scale == null ? null : scale.getTime());
        } else if (Scheduler.Event.class.isAssignableFrom(argument)) {
          runArguments.add(schedulerEvent);
        } else if (Resource.class.isAssignableFrom(argument) && resource != null) {
          runArguments.add(resource);
        } else if (Expression.class.isAssignableFrom(argument) && expression != null) {
          runArguments.add(expression);
        } else if (Urn.class.isAssignableFrom(argument) && urn != null) {
          runArguments.add(urn);
        } else if (LookupTable.class.isAssignableFrom(argument) && lookupTable != null) {
          runArguments.add(lookupTable);
        } else {
          scope.error(
              "Cannot map argument of type "
                  + argument.getCanonicalName()
                  + " to known objects in call to "
                  + method);
          runArguments.add(null);
        }
      }
      return runArguments;
    }

    return null;
  }
}
