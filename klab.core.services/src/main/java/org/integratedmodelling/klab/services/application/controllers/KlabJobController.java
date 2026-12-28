package org.integratedmodelling.klab.services.application.controllers;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.integratedmodelling.common.data.BaseDataImpl;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException;
import org.integratedmodelling.klab.api.services.runtime.objects.JobStatus;
import org.integratedmodelling.klab.services.JobManager;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.concurrent.CompletableFuture;

@RestController
@Tag(name = "Jobs", description = "Asynchronous job status, cancellation, and result retrieval")
public class KlabJobController {

  private final RequestAttributeSecurityContextRepository requestContexts =
      new RequestAttributeSecurityContextRepository();

  @Operation(
      summary = "Get job status",
      description = "Return the current status of an asynchronous job")
  @GetMapping(ServicesAPI.JOBS.STATUS)
  public JobStatus jobStatus(@PathVariable(name = "id") long id, Principal principal) {
    return jobManager(principal).status(id);
  }

  @Operation(summary = "Wait up to 300 ms for a job result to be published")
  @GetMapping(value = ServicesAPI.JOBS.STATUS, params = {"await=true", "waitFor!=publication"})
  public CompletableFuture<JobStatus> awaitJobStatus(
      @PathVariable(name = "id") long id, Principal principal, HttpServletRequest request,
      HttpServletResponse response) {
    return asyncJobManager(principal, request, response).statusWhenReady(id);
  }

  @Operation(summary = "Wait up to two seconds for publication and return only the job state")
  @GetMapping(value = ServicesAPI.JOBS.STATUS, params = "waitFor=publication")
  public CompletableFuture<JobStatus> awaitPublication(
      @PathVariable(name = "id") long id, Principal principal, HttpServletRequest request,
      HttpServletResponse response) {
    return asyncJobManager(principal, request, response).awaitPublication(id);
  }

  private JobManager asyncJobManager(
      Principal principal, HttpServletRequest request, HttpServletResponse response) {
    var manager = jobManager(principal);
    // The token filter authenticates the initial dispatch only. Keep the same authentication
    // on this request for Spring's ASYNC dispatch without creating an HTTP session.
    requestContexts.saveContext(SecurityContextHolder.getContext(), request, response);
    return manager;
  }

  private JobManager jobManager(Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      var scope = authorization.getScope();
      if (scope instanceof ServiceUserScope serviceSessionScope) {
        return serviceSessionScope.getJobManager();
      }
    }
    throw new KlabIllegalStateException("Unexpected runtime configuration");
  }

  @Operation(summary = "Cancel a job", description = "Request cancellation of an asynchronous job")
  @GetMapping(ServicesAPI.JOBS.CANCEL)
  public boolean cancelJob(@PathVariable(name = "id") long id, Principal principal) {
    if (principal instanceof EngineAuthorization authorization) {
      var scope = authorization.getScope();
      if (scope instanceof ServiceUserScope serviceSessionScope) {
        return serviceSessionScope.getJobManager().cancel(id);
      }
    }
    throw new KlabIllegalStateException("Unexpected runtime configuration");
  }

  @Operation(
      summary = "Get a job result",
      description = "Return the completed textual result of a job")
  @GetMapping(ServicesAPI.JOBS.RETRIEVE)
  public String retrieveJob(@PathVariable(name = "id") long id, Principal principal)
      throws Throwable {
    if (principal instanceof EngineAuthorization authorization) {
      var scope = authorization.getScope();
      if (scope instanceof ServiceUserScope serviceSessionScope) {
        return serviceSessionScope.getJobManager().getResult(id);
      }
    }
    throw new KlabIllegalStateException("Unexpected runtime configuration");
  }

  @Operation(
      summary = "Download job data",
      description = "Stream the binary data result produced by a job")
  @GetMapping(ServicesAPI.JOBS.RETRIEVE_DATA)
  public void retrieveData(
      @PathVariable(name = "id") long id, HttpServletResponse response, Principal principal) {

    if (principal instanceof EngineAuthorization authorization) {
      var scope = authorization.getScope();
      if (scope instanceof ServiceUserScope serviceSessionScope) {
        try {
          var ret = serviceSessionScope.getJobManager().getDataResult(id);
          if (ret instanceof BaseDataImpl dataImpl) {
            response.setContentType("application/octet-stream");
            var output = response.getOutputStream();
            dataImpl.copyTo(output);
            output.flush();
            return;
          }
          throw new KlabResourceAccessException("Job " + id + " has no serializable data result");
        } catch (Throwable t) {
          throw new KlabResourceAccessException(t);
        }
      }
    }
    throw new KlabResourceAccessException("Unauthorized access to job data");
  }
}
