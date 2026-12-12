package org.integratedmodelling.klab.api.lang.kim.impl;

import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Artifact.Type;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.kim.KimModel;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;

import java.io.Serial;
import java.util.ArrayList;
import java.util.List;

public class KimModelImpl extends KimStatementImpl implements KimModel {

    @Serial
    private static final long serialVersionUID = -6068429551009652469L;

    private List<KimObservable> dependencies = new ArrayList<>();
    private List<KimObservable> observables = new ArrayList<>();
    private Type type;
    private List<Urn> resourceUrns = new ArrayList<>();
    private boolean learningModel;
    private String learnedResourceId;
    private String urn;
    private List<Contextualizable> contextualization = new ArrayList<>();
    private String docstring;
    private String projectName;
    private boolean inactive;
    private Geometry coverage;
    private transient Scope declaredScope;
    private transient boolean twinProject;

    // The catalog wire mapper serializes fields. Store the effective visibility in the
    // inherited scope field and retain the author's declaration only in the workspace.
    void twinProject(boolean enabled) {
        if (enabled == twinProject) return;
        if (enabled) declaredScope = getScope();
        twinProject = enabled;
        setScope(declaredScope);
        if (!enabled) declaredScope = null;
    }

    @Override
    public void setScope(Scope scope) {
        if (twinProject) declaredScope = scope;
        super.setScope(twinProject && scope != Scope.PRIVATE ? Scope.PROJECT_PRIVATE : scope);
    }

    @Override
    public boolean isInactive() {
        return inactive;
    }

    public void setInactive(boolean inactive) {
        this.inactive = inactive;
    }

    @Override
    public List<KimObservable> getDependencies() {
        return this.dependencies;
    }

    @Override
    public List<KimObservable> getObservables() {
        return this.observables;
    }

    @Override
    public Artifact.Type getType() {
        return this.type;
    }

    @Override
    public List<Urn> getResourceUrns() {
        return this.resourceUrns;
    }

    @Override
    public boolean isLearningModel() {
        return this.learningModel;
    }

    @Override
    public String getUrn() {
        return this.urn;
    }

    @Override
    public List<Contextualizable> getContextualization() {
        return this.contextualization;
    }

    @Override
    public String getDocstring() {
        return this.docstring;
    }

    public void setDependencies(List<KimObservable> dependencies) {
        this.dependencies = dependencies;
    }

    public void setObservables(List<KimObservable> observables) {
        this.observables = observables;
    }

    public void setType(Type type) {
        this.type = type;
    }

    public void setResourceUrns(List<Urn> resourceUrns) {
        this.resourceUrns = resourceUrns;
    }

    public void setLearningModel(boolean learningModel) {
        this.learningModel = learningModel;
    }

    @Override
    public String getLearnedResourceId() {
        return learnedResourceId;
    }

    public void setLearnedResourceId(String learnedResourceId) {
        this.learnedResourceId = learnedResourceId;
    }

    public void setUrn(String urn) {
        this.urn = urn;
    }

    public void setContextualization(List<Contextualizable> contextualization) {
        this.contextualization = contextualization;
    }

    public void setDocstring(String docstring) {
        this.docstring = docstring;
    }

    @Override
    public String getProjectName() {
        return projectName;
    }

    @Override
    public <T> T format(CodeAppender<T> appender) {
        return null;
    }

    public void setProjectName(String projectName) {
        this.projectName = projectName;
    }

    @Override
    public Geometry getCoverage() {
        return coverage;
    }

    public void setCoverage(Geometry coverage) {
        this.coverage = coverage;
    }

}
