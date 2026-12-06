package org.integratedmodelling.common.services;

import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.impl.AbstractServiceCapabilities;
import org.integratedmodelling.klab.api.services.runtime.Notification;

import java.net.URL;
import java.util.*;

public class ResourcesCapabilitiesImpl extends AbstractServiceCapabilities implements ResourcesService.Capabilities {

    private KlabService.Type type;
    private boolean worldviewProvider;
    private String adoptedWorldview;
    private List<String> workspaceNames = new ArrayList<>();
    private List<Notification> serviceNotifications = new ArrayList<>();
    private boolean semanticSearchCapable;
    private int modelCandidateProtocol;
    private boolean resourceReviewEnabled;
    private boolean resourcePublicationAllowed;
    @Override public boolean isResourceReviewEnabled() { return resourceReviewEnabled; }
    public void setResourceReviewEnabled(boolean enabled) { resourceReviewEnabled = enabled; }
    @Override public boolean isResourcePublicationAllowed() { return resourcePublicationAllowed; }
    public void setResourcePublicationAllowed(boolean allowed) { resourcePublicationAllowed = allowed; }
    @Override public int getModelCandidateProtocol() { return modelCandidateProtocol; }
    public void setModelCandidateProtocol(int version) { this.modelCandidateProtocol = version; }

    @Override
    public KlabService.Type getType() {
        return type;
    }

    @Override
    public boolean isWorldviewProvider() {
        return worldviewProvider;
    }

    @Override
    public String getAdoptedWorldview() {
        return adoptedWorldview;
    }

    @Override
    public List<String> getWorkspaceNames() {
        return workspaceNames;
    }

    public void setType(KlabService.Type type) {
        this.type = type;
    }

    public void setWorldviewProvider(boolean worldviewProvider) {
        this.worldviewProvider = worldviewProvider;
    }

    public List<Notification> getServiceNotifications() {
        return serviceNotifications;
    }

    public void setServiceNotifications(List<Notification> serviceNotifications) {
        this.serviceNotifications = serviceNotifications;
    }

    public void setAdoptedWorldview(String adoptedWorldview) {
        this.adoptedWorldview = adoptedWorldview;
    }

    public void setWorkspaceNames(List<String> workspaceNames) {
        this.workspaceNames = workspaceNames;
    }

    @Override
    public boolean isSemanticSearchCapable() {
        return semanticSearchCapable;
    }

    public void setSemanticSearchCapable(boolean semanticSearchCapable) {
        this.semanticSearchCapable = semanticSearchCapable;
    }
}
