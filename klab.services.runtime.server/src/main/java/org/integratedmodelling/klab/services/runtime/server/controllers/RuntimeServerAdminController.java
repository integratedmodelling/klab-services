package org.integratedmodelling.klab.services.runtime.server.controllers;

import io.swagger.v3.oas.annotations.tags.Tag;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.runtime.server.RuntimeServer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.annotation.Secured;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Secured(Role.ADMINISTRATOR)
@Tag(name = "Runtime administration", description = "Administrative operations for runtime scopes and digital twins")
public class RuntimeServerAdminController {

    @Autowired
    private RuntimeServer runtimeService;

    @DeleteMapping("/api/v1/admin/digital-twins/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteTwin(@PathVariable("id") String key) {
        String id = TwinWebId.decode(key);
        RuntimeDashboardController.requireTwinIdentifier(id);
        var runtime = runtimeService.klabService();
        if (!runtime.status().isOperational()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        synchronized (runtime) {
            RuntimeDashboardController.deleteOwnedTwin(runtime, id);
        }
    }
}
