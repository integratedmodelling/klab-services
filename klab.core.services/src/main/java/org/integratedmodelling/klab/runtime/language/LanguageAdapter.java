package org.integratedmodelling.klab.runtime.language;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.integratedmodelling.common.lang.ContextualizableImpl;
import org.integratedmodelling.common.lang.QuantityImpl;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.common.lang.TernaryImpl;
import org.integratedmodelling.klab.api.collections.Constant;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.collections.Triple;
import org.integratedmodelling.klab.api.collections.impl.ConstantImpl;
import org.integratedmodelling.klab.api.collections.impl.IdentifierImpl;
import org.integratedmodelling.klab.api.collections.impl.PairImpl;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.ValueType;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.data.mediation.NumericRange;
import org.integratedmodelling.klab.api.data.mediation.impl.NumericRangeImpl;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabUnimplementedException;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.lang.*;
import org.integratedmodelling.klab.api.lang.AnnotationImpl;
import org.integratedmodelling.klab.api.lang.kactors.KActorsAction;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kactors.KActorsStatement;
import org.integratedmodelling.klab.api.lang.kactors.KActorsValue;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsActionImpl;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsArgumentsImpl;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsBehaviorImpl;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsStatementImpl;
import org.integratedmodelling.klab.api.lang.kactors.impl.KActorsValueImpl;
import org.integratedmodelling.klab.api.lang.kim.*;
import org.integratedmodelling.klab.api.lang.kim.impl.*;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.extension.Instance;
import org.integratedmodelling.klab.api.services.runtime.impl.ExpressionCodeImpl;
import org.integratedmodelling.klab.api.utils.Utils;
import org.integratedmodelling.languages.BehaviorSyntaxImpl;
import org.integratedmodelling.languages.QuantityLiteral;
import org.integratedmodelling.languages.RangeLiteral;
import org.integratedmodelling.languages.api.*;

/** Adapter to substitute the current ones, based on older k.IM grammars. */
public class LanguageAdapter {
  public static final LanguageAdapter INSTANCE = new LanguageAdapter();

  private static final Pattern STATIC_ACTION_PATTERN =
      Pattern.compile("^\\s*static\\s+action\\b", Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
  private static final Pattern SINGLE_CONSTANT_ANNOTATION_PATTERN =
      Pattern.compile(
          "^\\s*@?[A-Za-z][A-Za-z0-9_]*\\s*\\(\\s*([A-Z][A-Z0-9_]*(?:\\.[A-Z][A-Z0-9_]*)*)\\s*\\)\\s*$");
  private static final Pattern KIM_COMMENT = Pattern.compile("//[^\\r\\n]*|/\\*[\\s\\S]*?\\*/");
  private static final Pattern INIT_ANNOTATION =
      Pattern.compile("\\s*@?init\\s*(?:\\(\\s*(?:order\\s*=\\s*[+-]?\\s*\\d+\\s*)?\\))?\\s*");

  Map<String, Instance> instanceAnnotations = new HashMap<>();
  Map<String, Class<?>> instanceImplementations = new HashMap<>();

  public boolean registerInstanceClass(Instance annotation, Class<?> annotated) {

    if (instanceAnnotations.containsKey(annotation.value())) {
      return false;
    }

    instanceAnnotations.put(annotation.value(), annotation);
    instanceImplementations.put(annotation.value(), annotated);

    return true;
  }

  public KimObservable adaptObservable(
      ObservableSyntax observableSyntax,
      String namespace,
      String projectName,
      KlabAsset.KnowledgeClass documentClass) {

    var ret = new KimObservableImpl();

    ret.setLength(observableSyntax.getCodeLength());
    ret.setOffsetInDocument(observableSyntax.getCodeOffset());
    ret.setUrn(observableSyntax.encode());
    ret.setNamespace(namespace);
    ret.setUnit(observableSyntax.getUnit());
    ret.setCurrency(observableSyntax.getCurrency());
    ret.setOptional(observableSyntax.isOptional());
    if (observableSyntax.getObserverSemantics() != null) {
      ret.setObserverSemantics(
          adaptSemantics(
              observableSyntax.getObserverSemantics(), namespace, projectName, documentClass));
    }
    if (observableSyntax.getRange() != null && observableSyntax.getRange().size() == 2) {
      ret.setRange(
          new NumericRangeImpl(
              observableSyntax.getRange().get(0),
              observableSyntax.getRange().get(1),
              false,
              false));
    }
    for (var annotation : observableSyntax.getAnnotations()) {
      ret.getAnnotations().add(adaptAnnotation(annotation, namespace, projectName, documentClass));
    }
    if (observableSyntax.getSemantics().isPattern()) {
      ret.setPattern(observableSyntax.getSemantics().encode());
      ret.getPatternVariables().addAll(observableSyntax.getSemantics().getPatternVariables());
    } else {
      ret.setSemantics(
          adaptSemantics(observableSyntax.getSemantics(), namespace, projectName, documentClass));
      // Use the adapted semantic tree as the canonical definition. Older syntax
      // encoders omit restriction-level 'each', even though the tree retains it.
      // Preserve the observable suffix (mediators, observer and stated name).
      var encodedSemantics = observableSyntax.getSemantics().encode();
      if (encodedSemantics != null && ret.getUrn().startsWith(encodedSemantics)) {
        ret.setUrn(ret.getSemantics().getUrn() + ret.getUrn().substring(encodedSemantics.length()));
      }
      ret.setCodeName(
          ret.getSemantics().getType().contains(SemanticType.NOTHING)
              ? "invalid_observable"
              : observableSyntax.codeName());
      ret.setReferenceName(observableSyntax.referenceName());
      ret.setFormalName(observableSyntax.getStatedName());
    }

    // Older language encoders omit optionality from encode(), although the parsed
    // production requirement is present. Preserve it when the definition is sent
    // to a Reasoner or reparsed; this is not part of the Concept's semantic URN.
    if (ret.isOptional() && !ret.getUrn().endsWith(" optional")) {
      ret.setUrn(ret.getUrn() + " optional");
    }

    ret.setProjectName(projectName);
    ret.setDocumentClass(documentClass);

    // TODO value ops

    return ret;
  }

  private Annotation adaptAnnotation(
      FunctionCallSyntax annotation,
      String namespace,
      String projectName,
      KlabAsset.KnowledgeClass documentClass) {
    AnnotationImpl ret = new AnnotationImpl();
    var annotationName = annotation.getName();
    ret.setName(
        annotationName != null && annotationName.startsWith("@")
            ? annotationName.substring(1)
            : annotationName);
    String encoded = annotation.encode();
    Matcher singleConstantMatcher = SINGLE_CONSTANT_ANNOTATION_PATTERN.matcher(encoded);
    String singleConstant = singleConstantMatcher.matches() ? singleConstantMatcher.group(1) : null;
    for (var argument : annotation.getArguments().entrySet()) {
      var value = adaptValue(argument.getValue(), namespace, projectName, documentClass);
      if (FunctionCallSyntax.DEFAULT_ARGUMENT_NAME.equals(argument.getKey())
          || annotation.unnamedParameterIndex(argument.getKey()) >= 0) {
        /*
         * Newer syntax beans expose the grammar's singleConstant parameter, but the specialized
         * ParsedLiteral constructor does not mark it as an identifier. In that case adaptValue()
         * sees a String. The annotation encoding still distinguishes SAYHELLO from "SAYHELLO", so
         * preserve the lexical constant here without changing legitimate unnamed string values.
         */
        ret.putUnnamed(singleConstant == null ? value : Constant.create(singleConstant));
      } else {
        ret.put(argument.getKey(), value);
      }
    }
    /*
     * FunctionCallSyntax versions predating the single-constant fix omit an annotation argument
     * such as SAYHELLO from getArguments(), although the parser retains it in encode(). Recover
     * that unambiguous grammar case here so services remain compatible with those syntax beans.
     */
    if (ret.getUnnamedArguments().isEmpty()
        && annotation.getArguments().isEmpty()
        && singleConstant != null) {
      ret.putUnnamed(Constant.create(singleConstant));
    }
    // The parser exposes named arguments as a map and collapses repeated order keys. Preserve
    // the invalid form for the deployment planner, leaving other annotations on the same path.
    if (documentClass == KlabAsset.KnowledgeClass.NAMESPACE && "init".equals(ret.getName())
        && !INIT_ANNOTATION.matcher(KIM_COMMENT.matcher(encoded).replaceAll(" ")).matches()) {
      ret.put("order", encoded);
    }
    return ret;
  }

  private List<KimConceptImpl> asTokens(
      SemanticSyntax semanticSyntax,
      String namespace,
      String projectName,
      KlabAsset.KnowledgeClass documentClass) {
    List<KimConceptImpl> tokens = new ArrayList<>();
    for (var token : semanticSyntax) {
      tokens.add(adaptSemanticToken(token, namespace, projectName, documentClass));
    }
    return tokens;
  }

  private List<KimConceptImpl> asTokens(
      List<SemanticSyntax> second,
      String namespace,
      String projectName,
      KlabAsset.KnowledgeClass documentClass) {
    var ret = new ArrayList<KimConceptImpl>();
    for (var token : second) {
      ret.addAll(asTokens(token, namespace, projectName, documentClass));
    }
    return ret;
  }

  public KimConceptImpl adaptSemantics(
      SemanticSyntax semantics,
      String namespace,
      String projectName,
      KlabAsset.KnowledgeClass documentClass) {
    return adaptSemanticSequence(asTokens(semantics, namespace, projectName, documentClass));
  }

  /** Preserve parenthesized logical heads in identity category requirements only. */
  private KimConceptImpl adaptIdentityRequirement(
      SemanticSyntax syntax, String namespace, String projectName) {
    var tokens = new ArrayList<KimConceptImpl>();
    for (var token : syntax) {
      var adapted =
          adaptSemanticToken(token, namespace, projectName, KlabAsset.KnowledgeClass.ONTOLOGY);
      // Other modifiers retain their existing scope and adapter semantics.
      if (token.getUnaryOperator() == null
          && token.getRestrictions().stream()
              .allMatch(restriction ->
                  restriction.getFirst() == SemanticSyntax.BinaryOperator.OR
                      || restriction.getFirst() == SemanticSyntax.BinaryOperator.AND)
          && !token.getRestrictions().isEmpty()) {
        adapted.getOperands().clear();
        adapted.setExpressionType(KimConcept.Expression.SINGLETON);
        adapted.getType().removeAll(EnumSet.of(SemanticType.UNION, SemanticType.INTERSECTION));
        if (token.getHeadExpression() != null) {
          adapted.setObservable(
              adaptIdentityRequirement(token.getHeadExpression(), namespace, projectName));
        }
        adapted.resetDefinition();
        // The language parser appends outer logical clauses after a parenthesized
        // head's clauses. Folding in that order retains (A or B) and C.
        for (var restriction : token.getRestrictions()) {
          var operands = new ArrayList<KimConceptImpl>();
          for (var operand : restriction.getSecond()) {
            operands.add(adaptIdentityRequirement(operand, namespace, projectName));
          }
          var wrapper = new KimConceptImpl();
          wrapper.setNamespace(namespace);
          wrapper.setProjectName(projectName);
          wrapper.setDocumentClass(KlabAsset.KnowledgeClass.ONTOLOGY);
          wrapper.setObservable(adapted);
          wrapper.setType(new java.util.HashSet<>(adapted.getType()));
          wrapper.getType().removeAll(EnumSet.of(SemanticType.UNION, SemanticType.INTERSECTION));
          boolean union = restriction.getFirst() == SemanticSyntax.BinaryOperator.OR;
          wrapper.setExpressionType(
              union ? KimConcept.Expression.UNION : KimConcept.Expression.INTERSECTION);
          wrapper.getType().add(union ? SemanticType.UNION : SemanticType.INTERSECTION);
          wrapper.getOperands().add(adaptSemanticSequence(operands));
          wrapper.finalizeDefinition();
          adapted = wrapper;
        }
      }
      tokens.add(adapted);
    }
    return adaptSemanticSequence(tokens);
  }

  /** Fold sibling predicates onto their head; unary operands are grouped within each token. */
  private KimConceptImpl adaptSemanticSequence(List<KimConceptImpl> tokens) {

    if (tokens.isEmpty()) {
      throw new IllegalArgumentException("Empty semantic sequence");
    }

    // TODO first thing check if there are AND or OR restrictions and behave accordingly

    KimConceptImpl ret = null;
    Set<SemanticType> type = null;
    List<KimConcept> roles = new ArrayList<>();
    List<KimConcept> traits = new ArrayList<>();

    var isNothing = false;
    var observableIsCollective = false;
    for (var token : tokens) {
      if (token.getType().contains(SemanticType.OBSERVABLE)) {
        ret = token;
        observableIsCollective = token.isCollective();
        if (observableIsCollective) {
          token.setCollective(false);
          token.resetDefinition();
        }
      } else if (token.getType().contains(SemanticType.ROLE)) {
        roles.add(token);
      } else if (token.getType().contains(SemanticType.PREDICATE)) {
        traits.add(token);
      } else if (token.getType().contains(SemanticType.NOTHING)) {
        isNothing = true;
      }
    }

    if (ret == null) {
      // no observable
      ret = tokens.getLast();
      traits.remove(ret);
      roles.remove(ret);
    }

    ret.addTraits(traits, null);
    ret.addRoles(roles, null);
    applyExpressionStatus(ret);

    if (observableIsCollective) {
      ret.setCollective(true);
      ret.resetDefinition();
    }

    if (isNothing) {
      ret.setType(EnumSet.of(SemanticType.NOTHING));
    }

    return ret;
  }

  public KimConceptImpl adaptSemanticToken(
      SemanticSyntax semantics,
      String namespace,
      String projectName,
      KlabAsset.KnowledgeClass documentClass) {

    var ret = new KimConceptImpl();

    ret.setLength(semantics.getCodeLength());
    ret.setOffsetInDocument(semantics.getCodeOffset());
    ret.setType(adaptSemanticType(semantics.getType()));
    ret.setNegated(semantics.isNegated());
    ret.setCollective(semantics.isCollective());
    ret.setDeprecation(semantics.getDeprecation());
    ret.setDeprecated(semantics.getDeprecation() != null);
    ret.setNamespace(namespace);
    ret.setProjectName(projectName);
    ret.setDocumentClass(documentClass);
    ret.setPattern(semantics.isPattern());
    for (var annotation : semantics.getAnnotations()) {
      ret.getAnnotations().add(adaptAnnotation(annotation, namespace, projectName, documentClass));
    }
    ret.getPatternVariables().addAll(semantics.getPatternVariables());

    if (semantics.getPortionIdentity() != null) {
      ret.setPortionIdentity(adaptSemantics(semantics.getPortionIdentity(), namespace, projectName, documentClass));
      ret.setWholeIdentity(adaptSemantics(semantics.getWholeIdentity(), namespace, projectName, documentClass));
    }
    if (semantics.getHeadExpression() != null) {
      ret.setObservable(
          adaptSemantics(semantics.getHeadExpression(), namespace, projectName, documentClass));
    } else if (semantics.isLeafDeclaration() && semantics.getUnaryOperator() == null) {
      ret.setName(semantics.getObservable().concept().toString());
      ret.setNegated(semantics.isNegated() || semantics.getObservable().negated());
      retainReferenceFlags(ret, semantics.getObservable());
    } else {
      if (semantics.getType().is(SemanticSyntax.TypeCategory.VALID)) {
        ret.setObservable(adaptSemantics(semantics.getObservable(), semantics, documentClass));
      } else {
        ret.setObservable(KimConceptImpl.nothing());
        //        ret.setCodeName("invalid_concept");
      }
      for (var cr : semantics.getConceptReferences()) {
        // The language syntax can retain its head in the reference list (notably DOMAIN,
        // categorized as an observable there and as a predicate in the service API).
        // A head reference must never also qualify itself.
        if (java.util.Objects.equals(cr, semantics.getObservable())) continue;
        var trait = adaptSemantics(cr, semantics, documentClass);
        if (trait.is(SemanticType.ROLE)) {
          ret.getRoles().add(trait);
        } else if (trait.is(SemanticType.PREDICATE)) {
          ret.getTraits().add(trait);
        }
      }
    }

    if (semantics.getUnaryOperator() != null && semantics.getUnaryOperator().getFirst() != null) {
      // References in this token occur after the operator. Sibling tokens are applied
      // by adaptSemanticSequence to the resulting quality, outside this operand.
      var operand = new KimConceptImpl();
      operand.setObservable(ret.getObservable());
      operand.setType(new java.util.HashSet<>(ret.getObservable().getType()));
      operand
          .getType()
          .removeAll(EnumSet.of(SemanticType.ANY, SemanticType.ALL, SemanticType.NONE));
      operand.getTraits().addAll(ret.getTraits());
      operand.getRoles().addAll(ret.getRoles());
      ret.getTraits().clear();
      ret.getRoles().clear();
      ret.setObservable(operand);
      ret.setSemanticModifier(
          UnarySemanticOperator.valueOf(semantics.getUnaryOperator().getFirst().name()));
      // Older language beans can still carry the operand's type here.
      var modifiedType = ret.getSemanticModifier().apply(operand.getType());
      if (modifiedType != null && !operand.is(SemanticType.NOTHING)) ret.setType(modifiedType);
      if (semantics.getUnaryOperator().getSecond() != null
          && !semantics.getUnaryOperator().getSecond().isEmpty()) {

        var firstArgument = adaptSemanticSequence(
                asTokens(
                    semantics.getUnaryOperator().getSecond().getFirst(),
                    namespace,
                    projectName,
                    documentClass));
        if (ret.getSemanticModifier() == UnarySemanticOperator.CHANGED) {
          var arguments = semantics.getUnaryOperator().getSecond();
          if (arguments.size() != 2)
            throw new IllegalArgumentException("changed requires both from and to endpoints");
          ret.setChangedFrom(firstArgument);
          ret.setChangedTo(adaptSemanticSequence(asTokens(arguments.get(1), namespace, projectName, documentClass)));
        } else ret.setComparisonConcept(firstArgument);
      }
    }

    if (semantics.getUnaryOperator() == null
        && semantics.getObservable() != null
        && semantics.getObservable().concept().isAbstract()) {
      ret.getType().add(SemanticType.ABSTRACT);
    }
    if (semantics.getQuantifier() != null) {
      ret.getType().add(SemanticType.valueOf(semantics.getQuantifier().name()));
    }

    List<KimConceptImpl> logicalOperands = new ArrayList<>();
    SemanticSyntax.BinaryOperator logicalOperator = null;

    for (var restriction : semantics.getRestrictions()) {
      if (restriction.getFirst() == SemanticSyntax.BinaryOperator.ABOUT
          && (restriction.getSecond().size() != 1 || restriction.getThird())) {
        throw new IllegalArgumentException(
            "ABOUT requires one target per clause; repeat about for independent targets");
      }

      boolean collective = restriction.getThird();
      var operand =
          adaptSemanticSequence(
              asTokens(
                  restriction.getFirst() == SemanticSyntax.BinaryOperator.LINKING
                      ? List.of(restriction.getSecond().get(0))
                      : restriction.getSecond(),
                  namespace,
                  projectName,
                  documentClass));
      if (operand != null && collective) {
        operand.setCollective(true);
        operand.resetDefinition();
      }

      if (operand != null) {
        switch (restriction.getFirst()) {
          case ABOUT -> ret.getAbout().add(operand);
          case OF -> ret.setInherent(operand);
          case FOR -> ret.setGoal(operand);
          case WITH -> ret.setCompresent(operand);
          case ADJACENT -> ret.setAdjacent(operand);
          case OR, AND -> {
            logicalOperator = restriction.getFirst();
            logicalOperands.add(operand);
          }
          case CAUSING -> ret.setCaused(operand);
          case CAUSED_BY -> ret.setCausant(operand);
          case LINKING -> {
            ret.setRelationshipSource(operand);
            var target =
                adaptSemantics(
                    restriction.getSecond().get(1), namespace, projectName, documentClass);
            if (target != null && collective) {
              target.setCollective(true);
              target.resetDefinition();
            }
            ret.setRelationshipTarget(target);
          }
          case CONTAINING -> {
            // TODO
            throw new IllegalStateException("no syntax for containment");
          }
          case CONTAINED_IN -> {
            // TODO
            throw new IllegalStateException("no syntax for containment");
          }
          case DURING -> ret.setCooccurrent(operand);
        }
      }
    }

    if (logicalOperator != null) {
      ret.setExpressionType(
          logicalOperator == SemanticSyntax.BinaryOperator.OR
              ? KimConcept.Expression.UNION
              : KimConcept.Expression.INTERSECTION);
      ret.getType()
          .add(
              logicalOperator == SemanticSyntax.BinaryOperator.OR
                  ? SemanticType.UNION
                  : SemanticType.INTERSECTION);
      ret.getOperands().addAll(logicalOperands);
    }

    // Description values participate even where value-operator execution is not implemented.
    for (var valueOperator : semantics.getValueOperators()) {
      var value = adaptValue(valueOperator.getSecond(), namespace, projectName, documentClass);
      ret.getValueOperators()
          .add(
              org.integratedmodelling.klab.api.collections.Pair.of(
                  adaptValueOperator(valueOperator.getFirst()), value));
    }
    applyExpressionStatus(ret);
    ret.finalizeDefinition();

    return ret;
  }

  public KimNamespace adaptNamespace(
      NamespaceSyntax namespace,
      String projectName,
      Collection<Notification> notifications,
      long timestamp) {

    var ret = new KimNamespaceImpl();
    ret.setUrn(namespace.getUrn());
    ret.setScenario(namespace.isScenario());
    ret.setSourceCode(namespace.getSourceCode());
    ret.setProjectName(projectName);
    ret.getNotifications().addAll(notifications);
    ret.setLastUpdateTimestamp(timestamp);
    ret.setScope(
        namespace.getScope() == null
            ? KlabStatement.Scope.PUBLIC
            : KlabStatement.Scope.valueOf(namespace.getScope().name()));

    // Register table definitions before adapting models so forward references are deterministic.
    var namedTables = new LinkedHashMap<String, KimLookupTable>();
    for (var statement : namespace.getStatements()) {
      if (statement instanceof DefineSyntax define
          && define.getValue() instanceof ValueMappingSyntax) {
        var adapted = (KimSymbolDefinition) adaptDefine(define, ret);
        if (adapted.getValue() instanceof KimLookupTable table) {
          namedTables.put(define.getName(), table);
          namedTables.put(ret.getUrn() + "." + define.getName(), table);
        }
      }
    }

    // Unnamed resource alternatives inherit the same name from their observable. The catalog
    // and source receipts address a statement by URN, so preserve the first name and give
    // subsequent alternatives reproducible identities in declaration order.
    var modelNames = new HashMap<String, Integer>();
    for (var statement : namespace.getStatements()) {
      var adapted = adaptStatement(statement, ret, namedTables);
      if (adapted instanceof KimModelImpl model) {
        int ordinal = modelNames.merge(model.getUrn(), 1, Integer::sum);
        if (ordinal > 1 && !model.getResourceUrns().isEmpty()
            && !model.getObservables().isEmpty()
            && model.getObservables().getFirst().getFormalName() == null) {
          model.setUrn(model.getUrn() + "-" + ordinal);
        }
      }
      ret.getStatements().add(adapted);
    }

    return ret;
  }

  private KlabStatement adaptStatement(
      NamespaceStatementSyntax statement,
      KimNamespace namespace,
      Map<String, KimLookupTable> namedTables) {
    return switch (statement) {
      //            case InstanceSyntax instance -> adaptInstance(instance, namespace);
      case ModelSyntax model -> adaptModel(model, namespace, namedTables);
      case DefineSyntax define -> adaptDefine(define, namespace);
      default -> null;
    };
  }

  private KlabStatement adaptDefine(DefineSyntax define, KimNamespace namespace) {
    KimSymbolDefinitionImpl ret = new KimSymbolDefinitionImpl();
    ret.setDeprecated(define.getDeprecation() != null);
    ret.setDefineClass(define.getInstanceClass());
    ret.setUrn(namespace.getUrn() + "." + define.getName());
    ret.setOffsetInDocument(define.getCodeOffset());
    ret.setName(define.getName());
    ret.setLength(define.getCodeLength());
    ret.setNamespace(namespace.getUrn());
    ret.setProjectName(namespace.getProjectName());
    ret.setDefaulted(define.isDefaulted());
    for (var annotation : define.getAnnotations()) {
      ret.getAnnotations()
          .add(
              adaptAnnotation(
                  annotation,
                  namespace.getUrn(),
                  namespace.getProjectName(),
                  KlabAsset.KnowledgeClass.NAMESPACE));
    }
    ret.setDocumentClass(KlabAsset.KnowledgeClass.NAMESPACE);
    ret.setValue(
        adaptValue(
            define.getValue(),
            namespace.getUrn(),
            namespace.getProjectName(),
            KlabAsset.KnowledgeClass.NAMESPACE));
    return ret;
  }

  private KActorsValue adaptKActorsValue(
      ValueSyntax valueSyntax,
      String namespace,
      String projectName,
      List<Notification> notifications) {
    var ret = new KActorsValueImpl();
    setParsingData(valueSyntax, ret, namespace, projectName);
    ret.setType(
        switch (valueSyntax.getType()) {
          case NUMBER -> {
            ret.setStatedValue(valueSyntax.getPod(Number.class));
            yield ValueType.NUMBER;
          }
          case STRING -> {
            ret.setStatedValue(valueSyntax.getPod(String.class));
            yield ValueType.STRING;
          }
          case RANGE -> {
            ret.setStatedValue(adaptNumericRange(valueSyntax.getPod(RangeLiteral.class)));
            yield ValueType.RANGE;
          }
          case OBSERVABLE -> {
            ret.setStatedValue(
                adaptValue(
                    valueSyntax.getPod(Object.class),
                    namespace,
                    projectName,
                    KlabAsset.KnowledgeClass.BEHAVIOR));
            yield ValueType.OBSERVABLE;
          }
          case QUANTITY -> {
            QuantityImpl quantity = new QuantityImpl();
            quantity.setUnit(valueSyntax.getPod(QuantityLiteral.class).getUnit());
            quantity.setCurrency(valueSyntax.getPod(QuantityLiteral.class).getCurrency());
            quantity.setValue(valueSyntax.getPod(QuantityLiteral.class).getValue());
            ret.setStatedValue(quantity);
            yield ValueType.QUANTITY;
          }
          case CONSTANT -> {
            ret.setStatedValue(valueSyntax.getPod(Object.class));
            yield ValueType.CONSTANT;
          }
          case IDENTIFIER -> {
            ret.setStatedValue(valueSyntax.getPod(Object.class));
            yield ValueType.IDENTIFIER;
          }
          case BOOLEAN -> {
            ret.setStatedValue(valueSyntax.getPod(Boolean.class));
            yield ValueType.BOOLEAN;
          }
          case LIST -> {
            ret.setStatedValue(
                adaptValue(
                    valueSyntax.getPod(Object.class),
                    namespace,
                    projectName,
                    KlabAsset.KnowledgeClass.BEHAVIOR));
            yield ValueType.LIST;
          }
          case MAP -> {
            ret.setStatedValue(
                adaptValue(
                    valueSyntax.getPod(Object.class),
                    namespace,
                    projectName,
                    KlabAsset.KnowledgeClass.BEHAVIOR));
            yield ValueType.MAP;
          }
          case LOCALIZED_STRING_REFERENCE -> {
            ret.setStatedValue(valueSyntax.getPod(String.class));
            yield ValueType.LOCALIZED_KEY;
          }
          case ARGUMENT_REFERENCE -> {
            ret.setStatedValue(valueSyntax.getPod(Integer.class));
            yield ValueType.NUMBERED_PATTERN;
          }
          case TERNARY_EXPRESSION -> {
            var syntax = valueSyntax.getPod(TernaryExpressionSyntax.class);
            if (syntax == null || syntax.getCondition() == null) {
              notifications.add(
                  Notification.error(
                      valueSyntax, "The parser returned an incomplete ternary expression"));
            } else {
              var ternary = new TernaryImpl();
              ternary.setCondition(
                  adaptKActorsValue(syntax.getCondition(), namespace, projectName, notifications));
              ternary.setTrueCase(
                  adaptTernaryBranch(
                      valueSyntax,
                      syntax.getTrueValue(),
                      syntax.getTrueVerb(),
                      syntax.getTrueSwitch(),
                      namespace,
                      projectName,
                      notifications,
                      "true"));
              ternary.setFalseCase(
                  adaptTernaryBranch(
                      valueSyntax,
                      syntax.getFalseValue(),
                      syntax.getFalseVerb(),
                      syntax.getFalseSwitch(),
                      namespace,
                      projectName,
                      notifications,
                      "false"));
              ret.setStatedValue(ternary);
            }
            yield ValueType.TERNARY_EXPRESSION;
          }
          case EXPRESSION -> {
            ret.setStatedValue(
                normalizeDeferredExpression(
                    valueSyntax.getPod(String.class), valueSyntax.isQuoted()));
            yield ValueType.EXPRESSION;
          }
          case REGULAR_EXPRESSION -> {
            ret.setStatedValue(Pattern.compile(valueSyntax.getPod(String.class)));
            yield ValueType.REGEXP;
          }
          case NODATA -> {
            yield ValueType.NODATA;
          }
          case ANYTHING -> ValueType.ANYTHING;
          case EVERYTHING -> ValueType.ANYVALUE;
          case EMPTY -> ValueType.EMPTY;
          case ERROR -> ValueType.ERROR;
          case ANNOTATION -> {
            ret.setStatedValue(valueSyntax.getPod(String.class));
            yield ValueType.ANNOTATION;
          }
        });
    ret.setDeferred(valueSyntax.isQuoted());
    return ret;
  }

  /**
   * Current language artifacts correctly mark a backtick expression as deferred but may leave the
   * EXPR terminal's closing bracket in the extracted payload. Remove it only when it is provably an
   * unmatched delimiter, so a legitimate final index or list bracket remains untouched when the
   * syntax bean is corrected upstream.
   */
  private String normalizeDeferredExpression(String expression, boolean deferred) {
    if (!deferred || expression == null || !expression.endsWith("]")) {
      return expression;
    }
    int balance = 0;
    char quote = 0;
    boolean escaped = false;
    for (int i = 0; i < expression.length(); i++) {
      char c = expression.charAt(i);
      if (quote != 0) {
        if (escaped) {
          escaped = false;
        } else if (c == '\\') {
          escaped = true;
        } else if (c == quote) {
          quote = 0;
        }
      } else if (c == '\'' || c == '"') {
        quote = c;
      } else if (c == '[') {
        balance++;
      } else if (c == ']') {
        balance--;
      }
    }
    return balance < 0 ? expression.substring(0, expression.length() - 1) : expression;
  }

  private Object adaptTernaryBranch(
      ValueSyntax owner,
      ValueSyntax value,
      ActionStatementSyntax.Verb function,
      ActionStatementSyntax.Switch switchStatement,
      String namespace,
      String projectName,
      List<Notification> notifications,
      String branchName) {
    int alternatives =
        (value == null ? 0 : 1) + (function == null ? 0 : 1) + (switchStatement == null ? 0 : 1);
    if (alternatives != 1) {
      notifications.add(
          Notification.error(
              owner,
              "Exactly one value, functional verb, or functional switch is required in the "
                  + branchName
                  + " ternary branch"));
      return null;
    }
    if (value != null) {
      return adaptKActorsValue(value, namespace, projectName, notifications);
    }
    var behavior = new KActorsBehaviorImpl();
    behavior.setUrn(namespace);
    behavior.setProjectName(projectName);
    return function != null
        ? adaptVerb(function, behavior, null, notifications)
        : adaptSwitch(switchStatement, behavior, null, notifications);
  }

  /**
   * Adapt any value that can be part of a literal, recursively unparsing its contents. We only keep
   * the syntactic info for the top-level object.
   *
   * @param value
   * @return
   */
  private Object adaptValue(
      Object value, String namespace, String projectName, KlabAsset.KnowledgeClass documentClass) {

    if (value == null) {
      return null;
    }

    Object object = value;
    if (object instanceof ParsedLiteral parsedLiteral) {
      return adaptLiteral(parsedLiteral, namespace, projectName, documentClass);
    } else if (object instanceof ValueMappingSyntax mappingSyntax) {
      var syntheticNamespace = new KimNamespaceImpl();
      syntheticNamespace.setUrn(namespace);
      syntheticNamespace.setProjectName(projectName);
      return adaptLookupTable(mappingSyntax, syntheticNamespace, true);
    } else if (object instanceof ObservableSyntax observableSyntax) {
      object = adaptObservable(observableSyntax, namespace, projectName, documentClass);
    } else if (object instanceof SemanticSyntax semanticSyntax) {
      object = adaptSemantics(semanticSyntax, namespace, projectName, documentClass);
    }

    return switch (object) {
      case Map<?, ?> map -> {
        var ret = new LinkedHashMap<Object, Object>();
        for (Object key : map.keySet()) {
          ret.put(key, adaptValue(map.get(key), namespace, projectName, documentClass));
        }
        yield ret;
      }
      case Collection<?> collection -> {
        var ret = new ArrayList<>();
        for (Object item : collection) {
          ret.add(adaptValue(item, namespace, projectName, documentClass));
        }
        yield ret;
      }
      case ObservableSyntax observableSyntax ->
          adaptObservable(observableSyntax, namespace, projectName, documentClass);
      case RangeLiteral rangeLiteral -> {
        var range = new NumericRangeImpl();
        range.setLowerBound(rangeLiteral.getFrom().doubleValue());
        range.setUpperBound(rangeLiteral.getTo().doubleValue());
        range.setLowerExclusive(!rangeLiteral.isLeftInclusive());
        range.setUpperOpen(!rangeLiteral.isRightInclusive());
        yield range;
      }
      default -> object;
    };
  }

  private Object adaptLiteral(
      ParsedLiteral literal,
      String namespace,
      String projectName,
      KlabAsset.KnowledgeClass documentClass) {
    if (literal.getCurrency() != null) {
      var quantity = new QuantityImpl();
      quantity.setValue((Number) literal.getPod());
      quantity.setCurrency(literal.getCurrency());
      return quantity;
    } else if (literal.getUnit() != null) {
      var quantity = new QuantityImpl();
      quantity.setValue((Number) literal.getPod());
      quantity.setUnit(literal.getUnit());
      return quantity;
    } else if (literal.isIdentifier()) {
      if (Utils.Strings.isLowercase(literal.getPod().toString())) {
        var identifier = new IdentifierImpl();
        identifier.setValue(literal.getPod().toString());
        return identifier;
      } else {
        var constant = new ConstantImpl();
        constant.setValue(literal.getPod().toString());
        return constant;
      }
    }

    return adaptValue(literal.getPod(), namespace, projectName, documentClass);
  }

  private KlabStatement adaptModel(
      ModelSyntax model, KimNamespace namespace, Map<String, KimLookupTable> namedTables) {

    KimModelImpl ret = new KimModelImpl();

    ret.setLearningModel(model.getModelType() == ModelSyntax.ModelType.LEARN);
    ret.setLearnedResourceId(model.getLearnedComputationURN());

    ret.setScope(namespace.getScope());
    ret.setScope(
        model.getScope() == null
            ? namespace.getScope()
            : KlabStatement.Scope.valueOf(model.getScope().name()));
    ret.setNamespace(namespace.getUrn());
    ret.setDeprecated(model.getDeprecation() != null);
    ret.setDeprecation(model.getDeprecation());
    ret.setOffsetInDocument(model.getCodeOffset());
    ret.setLength(model.getCodeLength());
    ret.setProjectName(namespace.getProjectName());
    ret.setDocumentClass(KlabAsset.KnowledgeClass.NAMESPACE);
    ret.getResourceUrns().addAll(model.getResourceUrns().stream().map(u -> adaptUrn(u)).toList());
    for (var annotation : model.getAnnotations()) {
      ret.getAnnotations()
          .add(
              adaptAnnotation(
                  annotation,
                  namespace.getUrn(),
                  namespace.getProjectName(),
                  KlabAsset.KnowledgeClass.NAMESPACE));
    }

    // TODO docstring set through next-gen literate programming features

    boolean inactive = false;

    if (model.getDataType() != null) {
      switch (model.getDataType()) {
        case NUMBER -> {
          // MIERDA TODO needs a syntactic counterpart, too
          //              ret.getObservables().add(Observable.number(model.getName()));
        }
        case TEXT -> {}
        case BOOLEAN -> {}
        case SUBJECTS -> {}
        case EVENTS -> {}
        case RELATIONSHIPS -> {}
      }
      throw new KlabUnimplementedException("non-semantic model support");
    }

    KimObservable mainObservable = null;
    for (var observable : model.getObservables()) {
      var obs =
          adaptObservable(
              observable,
              namespace.getUrn(),
              namespace.getProjectName(),
              KlabAsset.KnowledgeClass.NAMESPACE);
      if (mainObservable == null) {
        mainObservable = obs;
      }
      ret.getObservables().add(obs);
      if (obs.getSemantics().is(SemanticType.NOTHING)) {
        inactive = true;
      }
    }
    for (var dependency : model.getDependencies()) {
      var obs =
          adaptObservable(
              dependency,
              namespace.getUrn(),
              namespace.getProjectName(),
              KlabAsset.KnowledgeClass.NAMESPACE);
      ret.getDependencies().add(obs);
      if (obs.getSemantics().is(SemanticType.NOTHING)) {
        inactive = true;
      }
    }

    if (Stream.concat(ret.getObservables().stream(), ret.getDependencies().stream())
        .anyMatch(org.integratedmodelling.klab.api.lang.kim.ExpressionStatus::isSubjective)) {
      ret.setScope(KlabStatement.Scope.PRIVATE);
    }

    var modelDescriptionType =
        mainObservable == null || mainObservable.getSemantics().is(SemanticType.NOTHING)
            ? "inactive"
            : mainObservable.getSemantics().getDescriptionType().getVerbalForm();
    ret.setUrn(namespace.getUrn() + "." + model.getName() + "-" + modelDescriptionType);
    ret.setInactive(inactive);

    for (var contextualizable : model.getContextualizations()) {
      try {
        var adapted = adaptContextualizable(contextualizable, namespace, namedTables);
        KimObservable target = ModelActionValidation.target(ret, adapted);
        ((ContextualizableImpl) adapted).setTarget(target);
        if (adapted.getTargetId() != null && target != null && target.getFormalName() != null)
          ((ContextualizableImpl) adapted).setTargetId(target.getFormalName());
        if (ConfigurationTerminationValidation.termination(adapted)
            && ConfigurationTerminationValidation.configuration(target))
          namespace
              .getNotifications()
              .add(
                  Notification.error(
                      ConfigurationTerminationValidation.UNSUPPORTED,
                      Notification.LexicalContext.of(adapted, namespace)));
        ret.getContextualization().add(adapted);
      } catch (KlabIllegalArgumentException e) {
        var notification = Notification.error(ret, e.getMessage());
        namespace.getNotifications().add(notification);
      }
    }

    return ret;
  }

  private Urn adaptUrn(org.eclipse.xtext.util.Pair<String, Map<Object, Object>> u) {
    if (u.getSecond().isEmpty()) return Urn.of(u.getFirst());
    Map<String, String> parameters = new HashMap<>();
    for (var entry : u.getSecond().entrySet()) {
      var value = entry.getValue();
      // ParsedLiteral.encode() adds source-language quotes to text.
      parameters.put(entry.getKey().toString(),
          value instanceof ParsedLiteral literal && literal.getPod() instanceof String text
              ? text : value.toString());
    }
    return Urn.of(u.getFirst(), parameters);
  }

  private Contextualizable adaptContextualizable(
      ModelSyntax.Contextualization contextualizable,
      KimNamespace namespace,
      Map<String, KimLookupTable> namedTables) {

    var ret = new ContextualizableImpl();

    ret.setOffsetInDocument(contextualizable.getCodeOffset());
    ret.setLength(contextualizable.getCodeLength());
    ret.setNamespace(namespace.getUrn());
    ret.setTargetId(contextualizable.getTarget());
    // Retain source phases for validators without activating previously unimplemented triggers.
    ConfigurationTerminationValidation.authoredPhases(
        ret, contextualizable.getTriggers().stream().map(Enum::name).toList());

    if (contextualizable.getContextualizable() instanceof FunctionCallSyntax functionCallSyntax) {
      ret.setServiceCall(
          adaptServiceCall(
              functionCallSyntax,
              namespace.getUrn(),
              namespace.getProjectName(),
              KlabAsset.KnowledgeClass.MODEL));
    } else if (contextualizable.getContextualizable() instanceof ParsedLiteral literal
        && literal.getPod() instanceof Number number) {
      // Inline numeric model heads are real INIT computations, including zero.
      ret.setLiteral(number);
    } else if (contextualizable.getContextualizable()
        instanceof ExpressionSyntax expressionSyntax) {
      ret.setExpression(adaptExpression(expressionSyntax, namespace));
      ret.setAction(contextualizable.isProcedure() ? Contextualizable.Action.DO
          : contextualizable.isIntegration() ? Contextualizable.Action.INTEGRATE : Contextualizable.Action.SET);
    } else if (contextualizable.getContextualizable() instanceof ValueMappingSyntax mappingSyntax) {
      switch (mappingSyntax.getKind()) {
        case CLASSIFICATION, DISCRETIZATION ->
            ret.setClassification(adaptClassification(mappingSyntax, namespace));
        case ACCORDING_TO -> ret.setAccordingTo(mappingSyntax.getReference());
        case RESOURCE_DISCRETIZATION -> throw new KlabIllegalArgumentException(
            "discretized according to a resource is not supported");
        case RESOURCE_CODES, RESOURCE_LOOKUP -> {
          try {
            var role = mappingSyntax.getKind() == ValueMappingSyntax.Kind.RESOURCE_CODES
                ? org.integratedmodelling.klab.api.services.resources.MappingProjection.Role.CODES : org.integratedmodelling.klab.api.services.resources.MappingProjection.Role.LOOKUP;
            var arguments = new ArrayList<String>();
            for (var argument : mappingSyntax.getArguments()) {
              if (argument.id() == null || argument.dimension() != null)
                throw new IllegalArgumentException("Resource lookups require positional names, ? or *");
              arguments.add(argument.id());
            }
            ret.setMappingReference(new org.integratedmodelling.klab.api.services.resources.MappingProjection.Reference(
                role, mappingSyntax.getReference(), arguments));
          } catch (IllegalArgumentException invalid) {
            throw new KlabIllegalArgumentException(invalid.getMessage());
          }
        }
        case LOOKUP, TWO_WAY_LOOKUP ->
            ret.setLookupTable(adaptLookupTable(mappingSyntax, namespace));
        case NAMED_LOOKUP -> {
          var template = namedTables.get(mappingSyntax.getReference());
          if (template == null) {
            template = namedTables.get(namespace.getUrn() + "." + mappingSyntax.getReference());
          }
          if (template == null) {
            throw new KlabIllegalArgumentException(
                "Unknown lookup table " + mappingSyntax.getReference());
          }
          var invocation = (KimLookupTableImpl) adaptLookupTable(mappingSyntax, namespace);
          invocation.setUrn(namespace.getUrn() + "." + mappingSyntax.getReference());
          invocation.setTable(template.getTable());
          invocation.setTwoWay(template.isTwoWay());
          invocation.setRowClassifiers(template.getRowClassifiers());
          invocation.setColumnClassifiers(template.getColumnClassifiers());
          KimValueMappingValidator.validateAndNormalize(invocation, false);
          ret.setLookupTable(invocation);
        }
      }
    } else {
      // TODO all others
      throw new KlabUnimplementedException("contextualizable " + contextualizable);
    }

    return ret;
  }

  private KimClassification adaptClassification(ValueMappingSyntax syntax, KimNamespace namespace) {
    var ret = new KimClassificationImpl();
    ret.setDiscretization(syntax.getKind() == ValueMappingSyntax.Kind.DISCRETIZATION);
    var classifiers = new ArrayList<PairImpl<KimConcept, KimClassifier>>();
    for (int i = 0; i < syntax.getRowClassifiers().size(); i++) {
      classifiers.add(
          new PairImpl<>(
              adaptSemantics(
                  syntax.getResults().get(i),
                  namespace.getUrn(),
                  namespace.getProjectName(),
                  KlabAsset.KnowledgeClass.MODEL),
              adaptClassifier(syntax.getRowClassifiers().get(i), namespace)));
    }
    ret.setClassifiers(classifiers);
    KimValueMappingValidator.validate(ret);
    return ret;
  }

  private KimLookupTable adaptLookupTable(ValueMappingSyntax syntax, KimNamespace namespace) {
    return adaptLookupTable(syntax, namespace, false);
  }

  private KimLookupTable adaptLookupTable(
      ValueMappingSyntax syntax, KimNamespace namespace, boolean definition) {
    var ret = new KimLookupTableImpl();
    if (syntax.getKind() == ValueMappingSyntax.Kind.NAMED_LOOKUP) {
      ret.setUrn(syntax.getReference());
    }
    ret.setTwoWay(syntax.getKind() == ValueMappingSyntax.Kind.TWO_WAY_LOOKUP);
    var table = new KimTableImpl();
    table.setTwoWay(ret.isTwoWay());
    table.setHeaders(new ArrayList<>(syntax.getHeaders()));
    table.setRowClassifiers(
        syntax.getRowClassifiers().stream()
            .map(classifier -> adaptClassifier(classifier, namespace))
            .toList());
    table.setColumnClassifiers(
        syntax.getColumnClassifiers().stream()
            .map(classifier -> adaptClassifier(classifier, namespace))
            .toList());
    var rows = new ArrayList<KimClassifier[]>();
    for (var sourceRow : syntax.getRows()) {
      var row = new KimClassifier[sourceRow.size()];
      for (int i = 0; i < sourceRow.size(); i++) {
        row[i] = adaptClassifier(sourceRow.get(i), namespace);
      }
      rows.add(row);
    }
    table.setRows(rows);
    ret.setTable(table);
    ret.setRowClassifiers(table.getRowClassifiers());
    ret.setColumnClassifiers(table.getColumnClassifiers());

    var arguments = new ArrayList<KimLookupTable.Argument>();
    for (var sourceArgument : syntax.getArguments()) {
      var argument = new KimLookupTable.Argument();
      argument.id = sourceArgument.id();
      argument.concept =
          sourceArgument.concept() == null
              ? null
              : adaptSemantics(
                  sourceArgument.concept(),
                  namespace.getUrn(),
                  namespace.getProjectName(),
                  KlabAsset.KnowledgeClass.MODEL);
      argument.dimension =
          sourceArgument.dimension() == null
              ? null
              : KimLookupTable.Argument.Dimension.valueOf(sourceArgument.dimension().name());
      arguments.add(argument);
    }
    ret.setArguments(arguments);
    KimValueMappingValidator.validateAndNormalize(
        ret, definition || syntax.getKind() == ValueMappingSyntax.Kind.NAMED_LOOKUP);
    return ret;
  }

  private KimClassifier adaptClassifier(ClassifierSyntax syntax, KimNamespace namespace) {
    var ret = new KimClassifierImpl();
    ret.setNegated(syntax.isNegated());
    switch (syntax.getKind()) {
      case CATCH_ALL -> ret.setCatchAll(true);
      case CATCH_ANYTHING -> ret.setCatchAnything(true);
      case NO_DATA -> ret.setNullMatch(true);
      case BOOLEAN -> ret.setBooleanMatch((Boolean) syntax.getValue());
      case NUMBER -> ret.setNumberMatch(((Number) syntax.getValue()).doubleValue());
      case TEXT -> ret.setStringMatch((String) syntax.getValue());
      case CONCEPT ->
          ret.setConceptMatch(
              (KimConcept)
                  adaptValue(
                      syntax.getValue(),
                      namespace.getUrn(),
                      namespace.getProjectName(),
                      KlabAsset.KnowledgeClass.MODEL));
      case INTERVAL ->
          ret.setIntervalMatch(
              new NumericRangeImpl(
                  syntax.getLowerBound().doubleValue(),
                  syntax.getUpperBound().doubleValue(),
                  !syntax.isLowerInclusive(),
                  !syntax.isUpperInclusive()));
      case RELATIONAL -> adaptRelationalClassifier(ret, syntax);
      case EXPRESSION -> {
        var expression = new ExpressionCodeImpl();
        expression.setCode((String) syntax.getValue());
        ret.setExpressionMatch(expression);
      }
      case QUANTITY -> {
        var value =
            adaptValue(
                syntax.getValue(),
                namespace.getUrn(),
                namespace.getProjectName(),
                KlabAsset.KnowledgeClass.MODEL);
        var quantity = new KimQuantityImpl();
        if (value instanceof Quantity source) {
          quantity.setValue(source.getValue());
          quantity.setUnit(source.getUnit());
          quantity.setCurrency(source.getCurrency());
        } else {
          quantity.setValue((Number) value);
        }
        ret.setQuantityMatch(quantity);
      }
      case DATE -> {
        var source = (ClassifierSyntax.DateValue) syntax.getValue();
        var date = new KimDateImpl();
        date.setYear(source.bc() ? -source.year() : source.year());
        date.setMonth(source.month());
        date.setDay(source.day());
        date.setHour(source.hour());
        date.setMin(source.minute());
        date.setSec(source.second());
        date.setMs(source.millisecond());
        date.setValid(true);
        ret.setDateMatch(date);
      }
      case SET -> {
        var matches = new ArrayList<KimClassifier>();
        for (var item : syntax.getSetValues()) {
          var value =
              adaptValue(
                  item,
                  namespace.getUrn(),
                  namespace.getProjectName(),
                  KlabAsset.KnowledgeClass.MODEL);
          matches.add(classifierForValue(value));
        }
        ret.setClassifierMatches(matches);
      }
    }
    ret.setType(classifierType(ret));
    return ret;
  }

  private void adaptRelationalClassifier(KimClassifierImpl target, ClassifierSyntax syntax) {
    double value = ((Number) syntax.getValue()).doubleValue();
    switch (syntax.getOperator()) {
      case ">=" -> target.setIntervalMatch(new NumericRangeImpl(value, null, false, true));
      case ">" -> target.setIntervalMatch(new NumericRangeImpl(value, null, true, true));
      case "<=" -> target.setIntervalMatch(new NumericRangeImpl(null, value, true, false));
      case "<" -> target.setIntervalMatch(new NumericRangeImpl(null, value, true, true));
      case "==", "=" -> target.setNumberMatch(value);
      case "!=" -> {
        target.setNumberMatch(value);
        target.setNegated(!target.isNegated());
      }
      default ->
          throw new KlabIllegalArgumentException(
              "Unsupported classifier operator " + syntax.getOperator());
    }
  }

  private KimClassifier classifierForValue(Object value) {
    var ret = new KimClassifierImpl();
    if (value == null) ret.setNullMatch(true);
    else if (value instanceof Number number) ret.setNumberMatch(number.doubleValue());
    else if (value instanceof Boolean bool) ret.setBooleanMatch(bool);
    else if (value instanceof String string) ret.setStringMatch(string);
    else if (value instanceof KimConcept concept) ret.setConceptMatch(concept);
    else throw new KlabIllegalArgumentException("Unsupported classifier set value " + value);
    ret.setType(classifierType(ret));
    return ret;
  }

  private org.integratedmodelling.klab.api.knowledge.Artifact.Type classifierType(
      KimClassifier classifier) {
    if (classifier.getConceptMatch() != null
        || (classifier.getConceptMatches() != null && !classifier.getConceptMatches().isEmpty())) {
      return org.integratedmodelling.klab.api.knowledge.Artifact.Type.CONCEPT;
    }
    if (classifier.getBooleanMatch() != null) {
      return org.integratedmodelling.klab.api.knowledge.Artifact.Type.BOOLEAN;
    }
    if (classifier.getNumberMatch() != null
        || classifier.getIntervalMatch() != null
        || classifier.getQuantityMatch() != null) {
      return org.integratedmodelling.klab.api.knowledge.Artifact.Type.NUMBER;
    }
    if (classifier.getStringMatch() != null) {
      return org.integratedmodelling.klab.api.knowledge.Artifact.Type.TEXT;
    }
    if (classifier.getDateMatch() != null) {
      return org.integratedmodelling.klab.api.knowledge.Artifact.Type.DATETIME;
    }
    return org.integratedmodelling.klab.api.knowledge.Artifact.Type.VALUE;
  }

  private ExpressionCode adaptExpression(
      ExpressionSyntax expressionSyntax, KimNamespace namespace) {
    var ret = new ExpressionCodeImpl();
    ret.setCode(expressionSyntax.getCode());
    ret.setForcedScalar(expressionSyntax.isScalar());
    ret.setLanguage(expressionSyntax.getLanguage());
    return ret;
  }

  //
  //    private KlabStatement adaptInstance(InstanceSyntax instance, KimNamespace namespace) {
  //        return null;
  //    }

  private KimConcept adaptSemantics(
      SemanticSyntax.ConceptData observable,
      SemanticSyntax source,
      KlabAsset.KnowledgeClass documentClass) {
    KimConceptImpl ret = new KimConceptImpl();
    // ConceptData carries a resolved descriptor, not source coordinates. Keep the
    // parsed token's span on its generated references as well as its wrapper so
    // an old descriptor cannot bypass source-based declaration-order validation.
    ret.setOffsetInDocument(source.getCodeOffset());
    ret.setLength(source.getCodeLength());
    ret.setUrn(observable.concept().namespace() + ":" + observable.concept().conceptName());
    ret.setName(ret.getUrn());
    ret.setType(adaptSemanticType(observable.concept().mainType()));
    retainReferenceFlags(ret, observable);
    ret.setNegated(observable.negated());
    ret.setNamespace(observable.concept().namespace());
    ret.setPattern(observable.concept().isPatternVariable());
    ret.resetDefinition();
    ret.setDocumentClass(documentClass);
    //    ret.computeUrn();
    return ret;
  }

  private void retainReferenceFlags(KimConceptImpl target, SemanticSyntax.ConceptData reference) {
    target.setDeclaredSubjective(reference.concept().isSubjective());
    if (reference.concept().isSubjective()) target.getType().add(SemanticType.SUBJECTIVE);
    if (reference.concept().isSealed()) target.getType().add(SemanticType.SEALED);
    if (reference.concept().isAbstract()) {
      target.getType().add(SemanticType.ABSTRACT);
    }
    if (reference.generic() != null) {
      target
          .getType()
          .add(
              switch (reference.generic()) {
                case "any" -> SemanticType.ANY;
                case "all" -> SemanticType.ALL;
                case "no" -> SemanticType.NONE;
                default ->
                    throw new IllegalArgumentException("Unknown selector: " + reference.generic());
              });
    }
  }

  private void applyExpressionStatus(KimConceptImpl target) {
    if (target.getDeclaredSubjective() == null) {
      target.setDeclaredSubjective(
          target.getObservable() == null && target.is(SemanticType.SUBJECTIVE));
    }
    var status = org.integratedmodelling.klab.api.lang.kim.ExpressionStatus.evaluate(target);
    target.getType().removeAll(EnumSet.of(SemanticType.ABSTRACT, SemanticType.SUBJECTIVE));
    target.getType().addAll(status);
  }

  private org.integratedmodelling.klab.api.lang.ValueOperator adaptValueOperator(
      SemanticSyntax.ValueOperator operator) {
    var value = org.integratedmodelling.klab.api.lang.ValueOperator.getOperator(operator.kim());
    if (value == null || value.nArguments != operator.arity())
      throw new IllegalStateException("Incompatible value operator definition for " + operator.kim());
    return value;
  }

  private Set<SemanticType> adaptSemanticType(SemanticSyntax.Type type) {
    var ret =
        switch (type) {
          case VOID, NOTHING -> EnumSet.of(SemanticType.NOTHING);
          case ACCELERATION ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.ACCELERATION);
          case AMOUNT ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.AMOUNT);
          case ANGLE ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.ANGLE);
          case AREA ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.AREA);
          case ATTRIBUTE -> EnumSet.of(SemanticType.PREDICATE, SemanticType.ATTRIBUTE);
          case RELATIONSHIP ->
              EnumSet.of(
                  SemanticType.OBSERVABLE, SemanticType.COUNTABLE, SemanticType.RELATIONSHIP);
          case BOND ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.COUNTABLE,
                  SemanticType.RELATIONSHIP,
                  SemanticType.BIDIRECTIONAL);
          case CHARGE ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.CHARGE);
          case CLASS ->
              EnumSet.of(SemanticType.OBSERVABLE, SemanticType.QUALITY, SemanticType.CLASS);
          case CONFIGURATION -> EnumSet.of(SemanticType.CONFIGURATION);
          case DOMAIN -> EnumSet.of(SemanticType.PREDICATE, SemanticType.DOMAIN);
          case DURATION ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.DURATION);
          case ELECTRIC_POTENTIAL ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.ELECTRIC_POTENTIAL);
          case ENERGY ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.ENERGY);
          case ENTROPY ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.ENTROPY);
          case EVENT ->
              EnumSet.of(SemanticType.OBSERVABLE, SemanticType.COUNTABLE, SemanticType.EVENT);
          case EXTENT -> EnumSet.of(SemanticType.EXTENT, SemanticType.QUALITY);
          case FUNCTIONAL_RELATIONSHIP ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.COUNTABLE,
                  SemanticType.RELATIONSHIP,
                  SemanticType.FUNCTIONAL);
          case GENERIC_QUALITY ->
              // A declared parent supplies specialized quality types; otherwise use Quality.
              EnumSet.of(SemanticType.OBSERVABLE, SemanticType.QUALITY);
          case IDENTITY -> EnumSet.of(SemanticType.PREDICATE, SemanticType.IDENTITY);
          case INDIVIDUAL_IDENTITY ->
              EnumSet.of(SemanticType.PREDICATE, SemanticType.IDENTITY, SemanticType.INDIVIDUAL);
          case LENGTH ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.LENGTH);
          case MASS ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.MASS);
          case MONEY ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.MONEY);
          case ORDERING -> EnumSet.of(SemanticType.PREDICATE, SemanticType.ORDERING); // TODO
          // attribute?
          case PRESSURE ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.PRESSURE);
          case PRIORITY ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.PRIORITY);
          case PROCESS -> EnumSet.of(SemanticType.OBSERVABLE, SemanticType.PROCESS);
          case QUANTITY ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.QUANTITY);
          case AGENT ->
              EnumSet.of(SemanticType.OBSERVABLE, SemanticType.COUNTABLE, SemanticType.AGENT);
          case REALM -> EnumSet.of(SemanticType.PREDICATE, SemanticType.REALM);
          case RESISTANCE ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.RESISTANCE);
          case RESISTIVITY ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.RESISTIVITY);
          case ROLE -> EnumSet.of(SemanticType.PREDICATE, SemanticType.ROLE);
          case STRUCTURAL_RELATIONSHIP ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.COUNTABLE,
                  SemanticType.RELATIONSHIP,
                  SemanticType.STRUCTURAL);
          case SUBJECT ->
              EnumSet.of(SemanticType.OBSERVABLE, SemanticType.COUNTABLE, SemanticType.SUBJECT);
          case TEMPERATURE ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.TEMPERATURE);
          case VELOCITY ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.VELOCITY);
          case VISCOSITY ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.VISCOSITY);
          case MONETARY_VALUE ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.MONETARY_VALUE);
          case VOLUME ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.VOLUME);
          case WEIGHT ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.WEIGHT);
          case PROBABILITY ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.PROBABILITY);
          case OCCURRENCE ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.OCCURRENCE);
          case PERCENTAGE ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.PERCENTAGE);
          case RATIO ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.RATIO);
          case UNCERTAINTY ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.UNCERTAINTY);
          case VALUE ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.VALUE);
          case PROPORTION ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.PROPORTION);
          case RATE ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.RATE);
          case PRESENCE ->
              EnumSet.of(SemanticType.OBSERVABLE, SemanticType.QUALITY, SemanticType.PRESENCE);
          case MAGNITUDE ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.MAGNITUDE);
          case NUMEROSITY ->
              EnumSet.of(
                  SemanticType.OBSERVABLE,
                  SemanticType.QUANTIFIABLE,
                  SemanticType.QUALITY,
                  SemanticType.NUMEROSITY);
        };

    // single source of truth for intensive/extensive nature
    // Language RATE's historical category is temporal. It must not impose a spatial flag;
    // the operator constructor obtains that character from the numeric operand.
    if (type != SemanticSyntax.Type.RATE && type.is(SemanticSyntax.TypeCategory.INTENSIVE)) {
      ret.add(SemanticType.INTENSIVE);
    } else if (type.is(SemanticSyntax.TypeCategory.EXTENSIVE)) {
      ret.add(SemanticType.EXTENSIVE);
    }
    return ret;
  }

  /** Adapt a strategy document only. Executable dataflows require a separate document contract. */
  public KimObservationStrategyDocument adaptStrategies(
      ObservationSyntax.StrategyDocument definition,
      String projectName,
      Collection<Notification> notifications,
      long timestamp) {
    var ret = new KimObservationStrategiesImpl();
    ret.setUrn(definition.getName());
    ret.setVersion(Version.create(definition.getVersion()));
    ret.setSourceCode(definition.getSourceCode());
    ret.setSource(adaptObservationSource(definition, definition.getName(), projectName));
    ret.setProjectName(projectName);
    ret.setLastUpdateTimestamp(timestamp);
    ret.setImports(new ArrayList<>(definition.getImports()));
    if (notifications != null) ret.getNotifications().addAll(notifications);
    ret.getNotifications().addAll(ret.getSource().getNotifications());
    adaptObservationMap(definition.getMetadata(), definition.getName(), projectName)
        .forEach(ret.getMetadata()::put);
    ret.setCoverage(
        adaptObservationMap(definition.getCoverage(), definition.getName(), projectName));
    for (var strategy : definition.getStrategies()) {
      var adapted = adaptStrategy(strategy, definition.getName(), projectName);
      ret.getStatements().add(adapted);
      ret.getNotifications().addAll(adapted.getNotifications());
    }
    // Collect ontology references from the adapted semantics, never from token matching.
    var visitor =
        new org.integratedmodelling.klab.runtime.language.KimObservationStrategyDocumentVisitor(
            new org.integratedmodelling.klab.runtime.language.KimObservationStrategyDocumentVisitor
                .LenientValidator(),
            null);
    visitor.visit(ret);
    visitor.getReferences().stream()
        .filter(ref ->
            ref.knowledgeClass() == KlabAsset.KnowledgeClass.CONCEPT && ref.urn().contains(":"))
        .forEach(ref ->
            ret.getReferencedNamespaces().add(ref.urn().substring(0, ref.urn().indexOf(':'))));
    return ret;
  }

  private Map<String, Object> adaptObservationMap(
      ParsedLiteral map, String namespace, String projectName) {
    var result = new LinkedHashMap<String, Object>();
    if (map != null) {
      var value =
          (Map<?, ?>)
              adaptValue(
                  map,
                  namespace,
                  projectName,
                  KlabAsset.KnowledgeClass.OBSERVATION_STRATEGY_DOCUMENT);
      for (var entry : value.entrySet()) {
        // Metadata and coverage are JSON objects; reject non-string keys rather than coerce
        // collisions.
        if (!(entry.getKey() instanceof String key))
          throw new KlabIllegalArgumentException(
              "Observation metadata/coverage keys must be strings");
        result.put(key, entry.getValue());
      }
    }
    return result;
  }

  private KimObservationPlan.Source adaptObservationSource(
      ObservationSyntax.Node syntax, String namespace, String projectName) {
    var source = new KimObservationPlanImpl.SourceImpl();
    source.setUri(syntax.uri() == null ? null : syntax.uri().toString());
    source.setCode(syntax.getSourceCode());
    source.setOffset(syntax.getCodeOffset());
    source.setLength(syntax.getCodeLength());
    for (var diagnostic : syntax.getNotifications()) {
      var message = diagnostic.message();
      var level =
          switch (message.level()) {
            case DEBUG -> Notification.Level.Debug;
            case INFO -> Notification.Level.Info;
            case WARNING -> Notification.Level.Warning;
            case ERROR -> Notification.Level.Error;
          };
      var notification =
          new org.integratedmodelling.klab.api.services.runtime.impl.NotificationImpl(
              message.message(), level);
      var lexical =
          new org.integratedmodelling.klab.api.services.runtime.impl.NotificationImpl
              .LexicalContextImpl();
      lexical.setDocumentUrn(namespace);
      lexical.setProjectUrn(projectName);
      lexical.setDocumentType(KlabAsset.KnowledgeClass.OBSERVATION_STRATEGY_DOCUMENT);
      lexical.setType(KlabAsset.KnowledgeClass.OBSERVATION_STRATEGY);
      lexical.setOffsetInDocument(source.getOffset());
      lexical.setLength(source.getLength());
      notification.setLexicalContext(lexical);
      source.getNotifications().add(notification);
    }
    return source;
  }

  private ServiceCall adaptServiceCall(
      FunctionCallSyntax functionCallSyntax,
      String namespace,
      String projectName,
      KlabAsset.KnowledgeClass documentClass) {

    ServiceCallImpl ret = new ServiceCallImpl();
    ret.setLength(functionCallSyntax.getCodeLength());
    ret.setOffsetInDocument(functionCallSyntax.getCodeOffset());
    ret.setNamespace(namespace);
    ret.setProjectName(projectName);
    ret.setUrn(functionCallSyntax.getName());
    ret.setSourceCode(functionCallSyntax.encode());

    for (String key : functionCallSyntax.getArguments().keySet()) {
      ret.getParameters()
          .put(
              key,
              adaptValue(
                  functionCallSyntax.getArguments().get(key),
                  namespace,
                  projectName,
                  documentClass));
    }

    // TODO unnamed parameters, annotations and all that

    return ret;
  }

  private KimObservationStrategy adaptStrategy(
      ObservationSyntax.StrategyDeclaration strategy, String namespace, String projectName) {
    var ret = new KimObservationStrategyImpl();
    ret.setRank(strategy.getRank());
    ret.setType(
        strategy.isIdentification()
            ? KimObservationStrategy.Type.IDENTIFICATION
            : KimObservationStrategy.Type.OBSERVATION);
    ret.setNamespace(namespace);
    ret.setUrn(strategy.getName());
    ret.setDescription(strategy.getDescription());
    ret.setOffsetInDocument(strategy.getCodeOffset());
    ret.setLength(strategy.getCodeLength());
    ret.setDeprecation(strategy.getDeprecation());
    ret.setDeprecated(strategy.getDeprecation() != null);
    ret.setProjectName(projectName);
    ret.setDocumentClass(KlabAsset.KnowledgeClass.OBSERVATION_STRATEGY_DOCUMENT);
    ret.setSource(adaptObservationSource(strategy, namespace, projectName));
    ret.getNotifications().addAll(ret.getSource().getNotifications());
    for (var annotation : strategy.getAnnotations())
      ret.getAnnotations()
          .add(adaptAnnotation(annotation, namespace, projectName, ret.getDocumentClass()));
    var adapter =
        new ObservationPlanAdapter(
            observable ->
                adaptObservable(observable, namespace, projectName, ret.getDocumentClass()),
            node -> {
              var source = adaptObservationSource(node, namespace, projectName);
              ret.getNotifications().addAll(source.getNotifications());
              return source;
            });
    ret.setSelection((KimObservationPlan.StrategySelection) adapter.adapt(strategy.getSelection()));
    for (var setup : strategy.getSetup())
      ret.getSetup().add((KimObservationPlan.StrategySetup) adapter.adapt(setup));
    ret.setPlan((KimObservationPlan.PlanBody) adapter.adapt(strategy.getBody()));
    return ret;
  }

  public KimOntology adaptOntology(
      OntologySyntax ontology,
      String projectName,
      Collection<Notification> notifications,
      long timestamp) {

    KimOntologyImpl ret = new KimOntologyImpl();

    ret.setUrn(ontology.getName());
    ret.getImportedOntologies().addAll(ontology.getImportedOntologies());
    ret.setSourceCode(ontology.getSourceCode());
    ret.getMetadata().put(Metadata.DC_COMMENT, ontology.getDescription());
    ontology
        .getMetadata()
        .forEach((key, value) ->
            ret.getMetadata()
                .put(
                    key.toString(),
                    adaptValue(
                        value,
                        ontology.getName(),
                        projectName,
                        KlabAsset.KnowledgeClass.ONTOLOGY)));
    ret.setVersion(Version.create(ontology.getVersion()));
    ret.setProjectName(projectName);
    ret.setLastUpdateTimestamp(timestamp);

    if (ontology.getDomain() == OntologySyntax.rootDomain) {
      ret.setDomain(KimOntology.rootDomain);
      for (var owlImport : ontology.getImportedCoreOntologies().keySet()) {
        ret.getOwlImports()
            .add(Pair.of(owlImport, ontology.getImportedCoreOntologies().get(owlImport)));
      }
    } else {
      ret.setDomain(
          adaptSemantics(
              ontology.getDomain(),
              ontology.getName(),
              projectName,
              KlabAsset.KnowledgeClass.ONTOLOGY));
    }

    for (var definition : ontology.getConceptDeclarations()) {
      ret.getStatements().add(adaptConceptDefinition(definition, ontology.getName(), projectName));
    }

    // Local language headers may predate canonical core-alias refinement. Reconcile the owned
    // adapted declarations and atomic parent references after all aliases are available.
    var refinedScope = new WorldviewValidationScope();
    refinedScope.addNamespace(ret);
    java.util.function.Consumer<KimConceptStatement> refine =
        new java.util.function.Consumer<>() {
          @Override
          public void accept(KimConceptStatement statement) {
            if (statement.isGenericQuality() && statement.getUpperConceptDefined() == null) {
              var kind =
                  refinedScope
                      .getConceptDescriptor(statement.getNamespace() + ":" + statement.getUrn())
                      .mainType();
              var refined = CoreAliasTypeSupport.forSyntaxType(kind, statement.getType());
              statement.getType().clear();
              statement.getType().addAll(refined);
              var parent = statement.getDeclaredParent();
              if (parent != null
                  && parent.getSemanticModifier() == null
                  && parent.getName() != null) {
                var name = parent.getName();
                if (!name.contains(":")) name = statement.getNamespace() + ":" + name;
                var parentKind = refinedScope.getConceptDescriptor(name).mainType();
                var parentTypes = CoreAliasTypeSupport.forSyntaxType(parentKind, parent.getType());
                parent.getType().clear();
                parent.getType().addAll(parentTypes);
              }
            }
            statement.getChildren().forEach(this);
          }
        };
    ret.getStatements().forEach(refine);

    ret.getNotifications().addAll(notifications);

    return ret;
  }

  private NumericRange adaptNumericRange(RangeLiteral range) {
    // TODO open/close; should distinguish integers for iterations etc.
    var ret = new NumericRangeImpl();
    ret.setLowerBound(range.getFrom().doubleValue());
    ret.setUpperBound(range.getTo().doubleValue());
    return ret;
  }

  private KimConceptStatement adaptConceptDefinition(
      ConceptDeclarationSyntax definition, String namespace, String projectName) {

    KimConceptStatementImpl ret = new KimConceptStatementImpl();

    ret.setUrn(definition.getName());
    ret.setNamespace(namespace);
    ret.setAbstract(definition.isAbstract());
    ret.setSealed(definition.isSealed());
    ret.setSubjective(definition.isSubjective());
    ret.setDocstring(definition.getDescription());
    ret.setAlias(definition.isAlias());
    ret.setDeniedAlias(definition.getDeniedAlias());
    for (var clause : definition.getDeclarationClauses()) {
      ret.getDeclarationClauses()
          .add(
              new KimConceptStatement.DeclarationClause(
                  clause.kind(), clause.text(), clause.offset(), clause.length()));
    }
    for (var reference : definition.getDeclaredReferences()) {
      var source = new KimConceptImpl();
      source.setName(reference.text());
      source.setNamespace(namespace);
      source.setProjectName(projectName);
      source.setDocumentClass(KlabAsset.KnowledgeClass.ONTOLOGY);
      source.setOffsetInDocument(reference.offset());
      source.setLength(reference.length());
      ret.getDeclaredReferences().add(source);
    }
    ret.setOffsetInDocument(definition.getCodeOffset());
    ret.setLength(definition.getCodeLength());
    ret.setDeprecation(definition.getDeprecation());
    ret.setDeprecated(definition.getDeprecation() != null);
    ret.setProjectName(projectName);
    var declaredType = definition.getDeclaredType();
    if (definition.isCoreDeclaration() && definition.getDeclaredParent() != null)
      declaredType =
          CoreAliasTypeSupport.syntaxType(definition.getDeclaredParent().encode(), declaredType);
    ret.setType(adaptSemanticType(declaredType));
    ret.setDeclaredRelationshipNature(
        org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Nature.valueOf(
            definition.getDeclaredRelationshipNature().name()));
    ret.setDeclaredRelationshipOrientation(
        org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Orientation.valueOf(
            definition.getDeclaredRelationshipOrientation().name()));
    if (ret.getType().contains(SemanticType.RELATIONSHIP))
      RelationshipDeclarationSupport.authored(ret).apply(ret.getType());
    ret.setGenericQuality(definition.isGenericQuality());
    ret.setDocumentClass(KlabAsset.KnowledgeClass.ONTOLOGY);
    for (var annotation : definition.getAnnotations()) {
      ret.getAnnotations()
          .add(
              adaptAnnotation(
                  annotation, namespace, projectName, KlabAsset.KnowledgeClass.ONTOLOGY));
    }

    if (definition.isDeniable() || ret.deniable()) {
      ret.getType().add(SemanticType.DENIABLE);
    }
    if (definition.isRescaling()) {
      ret.getType().add(SemanticType.RESCALING);
    }
    if (definition.isAbstract()) {
      ret.getType().add(SemanticType.ABSTRACT);
    }
    if (definition.isSealed()) {
      ret.getType().add(SemanticType.SEALED);
    }
    if (definition.isSubjective()) {
      ret.getType().add(SemanticType.SUBJECTIVE);
    }

    if (definition.isCoreDeclaration()) {
      ret.setUpperConceptDefined(definition.getDeclaredParent().encode());
    } else {
      ret.setDeclaredParent(
          definition.getDeclaredParent() == null
              ? null
              : adaptSemantics(
                  definition.getDeclaredParent(),
                  namespace,
                  projectName,
                  KlabAsset.KnowledgeClass.ONTOLOGY));
      if (ret.getDeclaredParent() != null && definition.isGenericQuality()) {
        var declaredFlags = new java.util.HashSet<>(ret.getType());
        declaredFlags.retainAll(
            EnumSet.of(
                SemanticType.ABSTRACT,
                SemanticType.SEALED,
                SemanticType.SUBJECTIVE,
                SemanticType.DENIABLE));
        ret.getType().clear();
        ret.getType().addAll(ret.getDeclaredParent().getType());
        ret.getType()
            .removeAll(
                EnumSet.of(
                    SemanticType.ABSTRACT,
                    SemanticType.SEALED,
                    SemanticType.SUBJECTIVE,
                    SemanticType.DENIABLE));
        ret.getType().addAll(declaredFlags);
      }
    }
    ret.setChildrenDisjoint(definition.isChildrenDisjoint());
    java.util.function.Function<SemanticSyntax, KimConcept> adapt =
        value -> adaptSemantics(value, namespace, projectName, KlabAsset.KnowledgeClass.ONTOLOGY);
    for (var rule : definition.getConsequenceRules()) {
      var source = rule.source();
      var recipient = rule.recipient();
      ret.getConsequenceRules()
          .add(
              new org.integratedmodelling.klab.api.lang.kim.KimConsequenceRule(
                  org.integratedmodelling.klab.api.lang.kim.KimConsequenceRule.Kind.valueOf(
                      rule.kind().name()),
                  adapt.apply(rule.target()),
                  new org.integratedmodelling.klab.api.lang.kim.KimConsequenceRule.Recipient(
                      org.integratedmodelling.klab.api.lang.kim.KimConsequenceRule.RecipientKind
                          .valueOf(recipient.kind().name()),
                      recipient.expression() == null ? null : adapt.apply(recipient.expression())),
                  rule.secondaryInherency() == null ? null : adapt.apply(rule.secondaryInherency()),
                  rule.within() == null ? null : adapt.apply(rule.within()),
                  new KimConceptStatement.DeclarationClause(
                      source.kind(), source.text(), source.offset(), source.length())));
    }
    if (definition.getDeclaredInherent() != null)
      ret.setDeclaredInherent(adapt.apply(definition.getDeclaredInherent()));
    definition
        .getInheritedPredicates()
        .forEach(value -> ret.getTraitsInherited().add(adapt.apply(value)));
    definition.getAffected().forEach(value -> ret.getQualitiesAffected().add(adapt.apply(value)));
    definition.getCreated().forEach(value -> ret.getObservablesCreated().add(adapt.apply(value)));
    definition.getAffectedBy().forEach(value -> ret.getAffectedBy().add(adapt.apply(value)));
    definition.getCreatedBy().forEach(value -> ret.getCreatedBy().add(adapt.apply(value)));
    if (!definition.getObservationallyContained().isEmpty()
        || !definition.getObservationalContainers().isEmpty()) {
      var self = new KimConceptImpl();
      self.setName(namespace + ":" + definition.getName());
      self.setUrn(namespace + ":" + definition.getName());
      self.setNamespace(namespace);
      self.setProjectName(projectName);
      self.setDocumentClass(KlabAsset.KnowledgeClass.ONTOLOGY);
      self.setType(EnumSet.copyOf(ret.getType()));
      definition
          .getObservationallyContained()
          .forEach(value ->
              ret.getObservationalContainments()
                  .add(new KimConceptStatement.ObservationalContainment(self, adapt.apply(value))));
      definition
          .getObservationalContainers()
          .forEach(value ->
              ret.getObservationalContainments()
                  .add(new KimConceptStatement.ObservationalContainment(adapt.apply(value), self)));
    }
    definition
        .getMetadata()
        .forEach((key, value) ->
            ret.getMetadata()
                .put(
                    key.toString(),
                    adaptValue(value, namespace, projectName, KlabAsset.KnowledgeClass.ONTOLOGY)));
    definition
        .getAppliesTo()
        .forEach(value ->
            ret.getAppliesTo()
                .add(
                    new org.integratedmodelling.klab.api.lang.kim.impl.ApplicableConceptImpl(
                        null, adapt.apply(value))));
    if (!definition.getRelationshipSources().isEmpty()
        || !definition.getRelationshipTargets().isEmpty()) {
      if (definition.getRelationshipSources().size() != 1
          || definition.getRelationshipTargets().size() != 1)
        throw new IllegalArgumentException("links requires exactly one source and one target");
      ret.getSubjectsLinked()
          .add(
              new org.integratedmodelling.klab.api.lang.kim.impl.ApplicableConceptImpl(
                  adapt.apply(definition.getRelationshipSources().getFirst()),
                  adapt.apply(definition.getRelationshipTargets().getFirst())));
    }
    for (var requirement : definition.getRequirements()) {
      if (requirement.type() == ConceptDeclarationSyntax.RequiresType.AUTHORITY) {
        ret.setAuthorityRequired(requirement.authority());
        requirement
            .parameters()
            .forEach((key, value) ->
                ret.getAuthorityParameters()
                    .put(
                        key.toString(),
                        adaptValue(
                            value, namespace, projectName, KlabAsset.KnowledgeClass.ONTOLOGY)));
      } else {
        var targets =
            switch (requirement.type()) {
              case IDENTITY -> ret.getRequiredIdentities();
              case REALM -> ret.getRequiredRealms();
              default -> throw new IllegalArgumentException("Unexpected requirement");
            };
        requirement
            .targets()
            .forEach(value ->
                targets.add(
                    requirement.type() == ConceptDeclarationSyntax.RequiresType.IDENTITY
                        ? adaptIdentityRequirement(value, namespace, projectName)
                        : adapt.apply(value)));
      }
    }
    for (var description : definition.getDescribes()) {
      var kind =
          switch (description.type()) {
            case BASIC_DESCRIPTION -> KimConceptStatement.DescriptionType.DESCRIBES;
            case DIRECT_PROPORTIONALITY -> KimConceptStatement.DescriptionType.INCREASES_WITH;
            case INVERSE_PROPORTIONALITY -> KimConceptStatement.DescriptionType.DECREASES_WITH;
            case MARK -> KimConceptStatement.DescriptionType.MARKS;
            case CLASSIFICATION -> KimConceptStatement.DescriptionType.CLASSIFIES;
            case DISCRETIZATION -> KimConceptStatement.DescriptionType.DISCRETIZES;
          };
      ret.getObservablesDescribed()
          .add(
              new org.integratedmodelling.klab.api.collections.impl.PairImpl<>(
                  adapt.apply(description.target()), kind));
      ret.setDescriptionValue(description.valueSource());
    }
    // Scoped clauses remain preserved in declarationClauses pending their interpretation.
    definition.getEmergesFrom().stream()
        .filter(value -> value.getContextualization() == null)
        .forEach(value -> ret.getEmergenceTriggers().add(adapt.apply(value)));
    // Declaration shorthand shares the canonical trigger list with emerges from.
    // Lift only this declaration's qualified head; nested referenced expressions retain scope.
    var parentHead = ret.getDeclaredParent();
    while (parentHead != null
        && parentHead.getSemanticModifier() == null
        && parentHead.getOperands().isEmpty()
        && parentHead.getObservable() != null
        && parentHead.getInherent() == null) parentHead = parentHead.getObservable();
    if (!ret.isAlias()
        && parentHead != null
        && parentHead.getSemanticModifier() == null
        && parentHead.getOperands().isEmpty()
        && parentHead.is(SemanticType.CONFIGURATION)
        && parentHead.getInherent() != null) {
      ret.getEmergenceTriggers().add(parentHead.getInherent());
      var source =
          ret.getDeclarationClauses().stream()
              .filter(c -> "isClause".equals(c.kind()))
              .findFirst()
              .orElseThrow(() ->
                  new IllegalArgumentException(
                      "Configuration emergence shorthand requires authored source provenance"));
      ret.getConsequenceRules()
          .add(
              new org.integratedmodelling.klab.api.lang.kim.KimConsequenceRule(
                  org.integratedmodelling.klab.api.lang.kim.KimConsequenceRule.Kind.EMERGES_FROM,
                  parentHead.getInherent(),
                  org.integratedmodelling.klab.api.lang.kim.KimConsequenceRule.Recipient.implicit(),
                  null,
                  null,
                  source));
      ((KimConceptImpl) parentHead).setInherent(null);
      ((KimConceptImpl) parentHead).resetDefinition();
      if (ret.getDeclaredParent() instanceof KimConceptImpl root) root.resetDefinition();
    }
    ret.getConsequenceRules()
        .sort(java.util.Comparator.comparingInt(rule -> rule.source().offset()));
    definition.getImplies().stream()
        .filter(value -> value.getContextualization() == null)
        .forEach(value -> ret.getImpliedObservables().add(adapt.apply(value)));
    for (var child : definition.getChildren()) {
      ret.getChildren().add(adaptConceptDefinition(child, namespace, projectName));
    }
    return ret;
  }

  public KActorsBehavior adaptBehavior(
      BehaviorSyntaxImpl syntax,
      String projectName,
      List<Notification> notifications,
      long timestamp) {

    var ret = new KActorsBehaviorImpl();
    var behaviorUrn = syntax.getUrn();

    ret.setUrn(behaviorUrn);
    ret.setLastUpdateTimestamp(timestamp);
    ret.setProjectName(projectName);
    ret.setSourceCode(syntax.encode());
    ret.setVersion(
        syntax.getVersion() == null
            ? Version.CURRENT_VERSION
            : Version.create(syntax.getVersion()));
    // BehaviorSyntax currently omits the already-parsed platform qualifier. Preserve it from
    // the declaration header until that syntax API exposes it directly.
    String header = syntax.encode().replaceAll("(?s)/\\*.*?\\*/|//[^\\r\\n]*", " ");
    var platform =
        Pattern.compile("^\\s*(?:public\\s+)?(web|desktop|mobile)\\s+app\\b").matcher(header);
    ret.setPlatform(
        platform.find()
            ? KActorsBehavior.Platform.valueOf(platform.group(1).toUpperCase(Locale.ROOT))
            : KActorsBehavior.Platform.ANY);
    ret.setDescription(syntax.getDocstring());
    ret.getProperties()
        .putAll(
            (Map<? extends String, ?>)
                adaptValue(
                    syntax.getProperties(),
                    behaviorUrn,
                    projectName,
                    KlabAsset.KnowledgeClass.BEHAVIOR));
    ret.setBehaviorType(
        switch (syntax.getType()) {
          case TESTCASE -> KActorsBehavior.Type.UNITTEST;
          case SCRIPT -> KActorsBehavior.Type.SCRIPT;
          case COMPONENT -> KActorsBehavior.Type.COMPONENT;
          case LIBRARY -> KActorsBehavior.Type.LIBRARY;
          case APPLICATION -> KActorsBehavior.Type.APP;
          case BEHAVIOR -> KActorsBehavior.Type.BEHAVIOR;
          case USER -> KActorsBehavior.Type.USER;
          case TASK -> KActorsBehavior.Type.TASK;
          case TRAIT -> KActorsBehavior.Type.TRAIT;
        });

    ret.setAnnotations(
        syntax.getAnnotations().stream()
            .map(annotation ->
                adaptAnnotation(
                    annotation, behaviorUrn, projectName, KlabAsset.KnowledgeClass.BEHAVIOR))
            .toList());

    for (var imp : syntax.getImports()) {
      var imported = new KActorsBehaviorImpl.ImportImpl();
      imported.setOffsetInDocument(imp.offsetInCode());
      imported.setLength(imp.lenght());
      imported.setImportedBehavior(imp.source());
      imported.setImportedAlias(imp.alias());
      imported.getImportedComponents().addAll(imp.imports());
      ret.getImports().add(imported);
    }

    for (var inh : syntax.getInherited()) {
      var imported = new KActorsBehaviorImpl.ImportImpl();
      imported.setOffsetInDocument(inh.offsetInCode());
      imported.setLength(inh.lenght());
      imported.setImportedBehavior(inh.source());
      imported.setImportedAlias(inh.alias());
      imported.getImportedComponents().addAll(inh.imports());
      ret.getInheritedBehaviors().add(imported);
    }

    for (var action : syntax.getActions()) {
      ret.getStatements().add(adaptAction(action, ret, behaviorUrn, projectName, notifications));
    }
    ret.setNotifications(new ArrayList<>(notifications));

    return ret;
  }

  private KActorsAction adaptAction(
      ActionSyntax action,
      KActorsBehavior behavior,
      String namespace,
      String projectName,
      List<Notification> notifications) {

    var ret = new KActorsActionImpl();
    setParsingData(action, ret, namespace, projectName);

    ret.setUrn(action.getName());
    ret.getArguments()
        .addAll(
            action.getArgumentNames().stream()
                .map(argument ->
                    new KActorsActionImpl.ArgumentImpl(
                        argument.getFirst(),
                        argument.getSecond() == null
                            ? null
                            : adaptAnnotation(
                                argument.getSecond(),
                                namespace,
                                projectName,
                                KlabAsset.KnowledgeClass.BEHAVIOR)))
                .toList());
    // ActionSyntax currently exposes the action source but not the grammar's `static` attribute.
    // Preserve the semantic contract until that syntax-bean accessor is available.
    ret.setStatic(STATIC_ACTION_PATTERN.matcher(action.encode()).find());
    for (var statement : action.getStatements()) {
      ret.getCode().add(adaptActionStatement(statement, behavior, ret, notifications));
    }
    return ret;
  }

  /**
   * Add lexical context to a language asset
   *
   * @param syntax
   * @param ret
   */
  private void setParsingData(
      ParsedObject syntax, KimAssetImpl ret, String namespace, String projectName) {
    ret.setOffsetInDocument(syntax.getCodeOffset());
    ret.setLength(syntax.getCodeLength());
    ret.setProjectName(projectName);
    ret.setDeprecation(syntax.getDeprecation());
    ret.setDeprecated(syntax.getDeprecation() != null);
    ret.setAnnotations(
        syntax.getAnnotations().stream()
            .map(annotation ->
                adaptAnnotation(
                    annotation, namespace, projectName, KlabAsset.KnowledgeClass.BEHAVIOR))
            .toList());
    if (ret instanceof KimStatementImpl statement) {
      statement.setNamespace(namespace);
      statement.setDocumentClass(KlabAsset.KnowledgeClass.BEHAVIOR);
    }
  }

  private KActorsStatement adaptActionStatement(
      ActionStatementSyntax statement,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    // TODO
    var ret =
        switch (statement) {
          case ActionStatementSyntax.Assert assertion ->
              adaptAssert(assertion, behavior, action, notifications);
          case ActionStatementSyntax.Assignment assign ->
              adaptAssign(assign, behavior, action, notifications);
          case ActionStatementSyntax.Verb verbStatement ->
              adaptVerb(verbStatement, behavior, action, notifications);
          case ActionStatementSyntax.Do doStatement ->
              adaptDo(doStatement, behavior, action, notifications);
          case ActionStatementSyntax.For forStatement ->
              adaptFor(forStatement, behavior, action, notifications);
          case ActionStatementSyntax.If ifStatement ->
              adaptIf(ifStatement, behavior, action, notifications);
          case ActionStatementSyntax.Return returnStatement ->
              adaptReturn(returnStatement, behavior, action, notifications);
          case ActionStatementSyntax.While whileStatement ->
              adaptWhile(whileStatement, behavior, action, notifications);
          case ActionStatementSyntax.Text textStatement ->
              adaptText(textStatement, behavior, action, notifications);
          case ActionStatementSyntax.Fire fireStatement ->
              adaptFire(fireStatement, behavior, action, notifications);
          case ActionStatementSyntax.Fail failStatement ->
              adaptFail(failStatement, behavior, action, notifications);
          case ActionStatementSyntax.Break breakStatement ->
              adaptBreak(breakStatement, behavior, action, notifications);
          case ActionStatementSyntax.Group groupStatement ->
              adaptGroup(groupStatement, behavior, action, notifications);
          case ActionStatementSyntax.Switch switchStatement ->
              adaptSwitch(switchStatement, behavior, action, notifications);
          case ActionStatementSyntax.Yield yieldStatement ->
              adaptYield(yieldStatement, behavior, action, notifications);
          default ->
              throw new KlabIllegalArgumentException("unknown action statement type: " + statement);
        };

    setParsingData(statement, (KimAssetImpl) ret, behavior.getUrn(), behavior.getProjectName());
    var implementation = (KActorsStatementImpl) ret;
    implementation.setSequential(statement.isSequential());
    implementation.setTag(statement.getTag());
    final var metadata = Metadata.create();
    statement
        .getTrailingMetadata()
        .forEach((key, value) ->
            metadata.put(
                key,
                value instanceof ValueSyntax syntax
                    ? adaptKActorsValue(
                        syntax, behavior.getUrn(), behavior.getProjectName(), notifications)
                    : value));
    implementation.setMetadata(metadata);

    return ret;
  }

  private KActorsStatement.Fail adaptFail(
      ActionStatementSyntax.Fail failStatement,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    var ret = new KActorsStatementImpl.FailImpl();
    ret.setMessage(failStatement.getMessage());
    return ret;
  }

  private KActorsStatement.Assignment adaptAssign(
      ActionStatementSyntax.Assignment assign,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    // TODO
    var ret = new KActorsStatementImpl.AssignmentImpl();
    ret.setVariable(assign.getVariable());
    ret.setAssignmentScope(
        assign.getScope() == ActionStatementSyntax.Assignment.Scope.BLOCK
            ? KActorsStatement.Assignment.Scope.FRAME
            : KActorsStatement.Assignment.Scope.ACTOR);
    ret.setAdaptedBehaviorUrn(assign.getCastToBehavior());
    if (assign.getValue() != null) {
      ret.setValue(
          adaptKActorsValue(
              assign.getValue(), behavior.getUrn(), behavior.getProjectName(), notifications));
    } else if (assign.getFunction() != null) {
      ret.setFunction(adaptVerb(assign.getFunction(), behavior, action, notifications));
    } else if (assign.getSwitchStatement() != null) {
      ret.setSwitch(adaptSwitch(assign.getSwitchStatement(), behavior, action, notifications));
    }
    return ret;
  }

  private KActorsStatement.Do adaptDo(
      ActionStatementSyntax.Do doStatement,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    var ret = new KActorsStatementImpl.DoImpl();
    ret.setCondition(
        doStatement.getCondition() == null
            ? null
            : adaptKActorsValue(
                doStatement.getCondition(),
                behavior.getUrn(),
                behavior.getProjectName(),
                notifications));
    ret.setFunction(
        doStatement.getFunction() == null
            ? null
            : adaptVerb(doStatement.getFunction(), behavior, action, notifications));
    ret.setAdaptedBehaviorUrn(doStatement.getCastToBehavior());
    ret.setBody(adaptActionStatement(doStatement.getStatement(), behavior, action, notifications));
    return ret;
  }

  private KActorsStatement.For adaptFor(
      ActionStatementSyntax.For forStatement,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    var ret = new KActorsStatementImpl.ForImpl();
    ret.setVariable(forStatement.getVariable());
    ret.setIterable(
        forStatement.getCondition() == null
            ? null
            : adaptKActorsValue(
                forStatement.getCondition(),
                behavior.getUrn(),
                behavior.getProjectName(),
                notifications));
    ret.setFunction(
        forStatement.getFunction() == null
            ? null
            : adaptVerb(forStatement.getFunction(), behavior, action, notifications));
    ret.setAdaptedBehaviorUrn(forStatement.getCastToBehavior());
    ret.setBody(adaptActionStatement(forStatement.getStatement(), behavior, action, notifications));
    return ret;
  }

  private KActorsStatement.If adaptIf(
      ActionStatementSyntax.If ifStatement,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    var ret = new KActorsStatementImpl.IfImpl();
    var thenBranch = ifStatement.getThenBranch();
    ret.setCondition(
        thenBranch.getCondition() == null
            ? null
            : adaptKActorsValue(
                thenBranch.getCondition(),
                behavior.getUrn(),
                behavior.getProjectName(),
                notifications));
    ret.setFunction(
        thenBranch.getFunction() == null
            ? null
            : adaptVerb(thenBranch.getFunction(), behavior, action, notifications));
    ret.setAdaptedBehaviorUrn(ifStatement.getCastToBehavior());
    ret.setThenBody(
        adaptActionStatement(thenBranch.getStatement(), behavior, action, notifications));
    ret.setElseIfs(
        ifStatement.getElseIfBranches().stream()
            .map(branch ->
                Pair.of(
                    Triple.of(
                        (branch.getCondition() == null
                            ? null
                            : adaptKActorsValue(
                                branch.getCondition(),
                                behavior.getUrn(),
                                behavior.getProjectName(),
                                notifications)),
                        (branch.getFunction() == null
                            ? null
                            : adaptVerb(branch.getFunction(), behavior, action, notifications)),
                        branch.getCastToBehavior()),
                    adaptActionStatement(branch.getStatement(), behavior, action, notifications)))
            .toList());
    ret.setElseBody(
        ifStatement.getElseStatement() == null
            ? null
            : adaptActionStatement(
                ifStatement.getElseStatement(), behavior, action, notifications));
    return ret;
  }

  private KActorsStatement.Return adaptReturn(
      ActionStatementSyntax.Return returnStatement,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    var ret = new KActorsStatementImpl.ReturnImpl();
    ret.setAdaptedBehaviorUrn(returnStatement.getCastToBehavior());
    if (returnStatement.getReturnValue() != null) {
      ret.setValue(
          adaptKActorsValue(
              returnStatement.getReturnValue(),
              behavior.getUrn(),
              behavior.getProjectName(),
              notifications));
    } else if (returnStatement.getFunction() != null) {
      ret.setFunction(adaptVerb(returnStatement.getFunction(), behavior, action, notifications));
    } else if (returnStatement.getSwitchStatement() != null) {
      ret.setSwitch(
          adaptSwitch(returnStatement.getSwitchStatement(), behavior, action, notifications));
    }
    return ret;
  }

  private KActorsStatement.Yield adaptYield(
      ActionStatementSyntax.Yield yieldStatement,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    var ret = new KActorsStatementImpl.YieldImpl();
    ret.setAdaptedBehaviorUrn(yieldStatement.getCastToBehavior());
    if (yieldStatement.getReturnValue() != null) {
      ret.setValue(
          adaptKActorsValue(
              yieldStatement.getReturnValue(),
              behavior.getUrn(),
              behavior.getProjectName(),
              notifications));
    } else if (yieldStatement.getFunction() != null) {
      ret.setFunction(adaptVerb(yieldStatement.getFunction(), behavior, action, notifications));
    } else if (yieldStatement.getSwitchStatement() != null) {
      ret.setSwitch(
          adaptSwitch(yieldStatement.getSwitchStatement(), behavior, action, notifications));
    }
    return ret;
  }

  private KActorsStatement.While adaptWhile(
      ActionStatementSyntax.While whileStatement,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    var ret = new KActorsStatementImpl.WhileImpl();
    ret.setCondition(
        whileStatement.getCondition() == null
            ? null
            : adaptKActorsValue(
                whileStatement.getCondition(),
                behavior.getUrn(),
                behavior.getProjectName(),
                notifications));
    ret.setFunction(
        whileStatement.getFunction() == null
            ? null
            : adaptVerb(whileStatement.getFunction(), behavior, action, notifications));
    ret.setAdaptedBehaviorUrn(reflectedCastToBehavior(whileStatement));
    ret.setBody(
        adaptActionStatement(whileStatement.getStatement(), behavior, action, notifications));
    return ret;
  }

  private KActorsStatement.Text adaptText(
      ActionStatementSyntax.Text textStatement,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    var ret = new KActorsStatementImpl.TextImpl();
    ret.setText(textStatement.getText());
    return ret;
  }

  private KActorsStatement.Fire adaptFire(
      ActionStatementSyntax.Fire fireStatement,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    var ret = new KActorsStatementImpl.FireImpl();
    ret.setAdaptedBehaviorUrn(fireStatement.getCastToBehavior());
    if (fireStatement.getFiredValue() != null) {
      ret.setValue(
          adaptKActorsValue(
              fireStatement.getFiredValue(),
              behavior.getUrn(),
              behavior.getProjectName(),
              notifications));
    } else if (fireStatement.getFunction() != null) {
      ret.setFunction(adaptVerb(fireStatement.getFunction(), behavior, action, notifications));
    } else if (fireStatement.getSwitchStatement() != null) {
      ret.setSwitch(
          adaptSwitch(fireStatement.getSwitchStatement(), behavior, action, notifications));
    }
    return ret;
  }

  private KActorsStatement.Break adaptBreak(
      ActionStatementSyntax.Break breakStatement,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    // TODO
    var ret = new KActorsStatementImpl.BreakImpl();
    return ret;
  }

  private KActorsStatement.Group adaptGroup(
      ActionStatementSyntax.Group groupStatement,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    var ret = new KActorsStatementImpl.GroupImpl();
    ret.setStatements(
        groupStatement.getStatements().stream()
            .map(statement -> adaptActionStatement(statement, behavior, action, notifications))
            .toList());
    return ret;
  }

  private KActorsStatement.Assert adaptAssert(
      ActionStatementSyntax.Assert assertion,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    var ret = new KActorsStatementImpl.AssertImpl();
    var arguments = Parameters.<String>create();
    arguments.putAll(adaptArguments(assertion.getArguments(), behavior, action, notifications));
    ret.setArguments(arguments);
    ret.setAssertions(
        assertion.getAssertions().stream()
            .map(syntax -> {
              var adapted = new KActorsStatementImpl.AssertImpl.AssertionImpl();
              setParsingData(syntax, adapted, behavior.getUrn(), behavior.getProjectName());
              adapted.setExpression(
                  syntax.getExpression() == null
                      ? null
                      : adaptKActorsValue(
                          syntax.getExpression(),
                          behavior.getUrn(),
                          behavior.getProjectName(),
                          notifications));
              adapted.setCalls(
                  syntax.getMethodCall() == null
                      ? List.of()
                      : List.of(
                          adaptVerb(syntax.getMethodCall(), behavior, action, notifications)));
              if (syntax.getExpectedValue() != null) {
                adapted.setValue(
                    adaptKActorsValue(
                        syntax.getExpectedValue(),
                        behavior.getUrn(),
                        behavior.getProjectName(),
                        notifications));
              } else if (syntax.isOk()) {
                var ok = new KActorsValueImpl();
                ok.setType(ValueType.BOOLEAN);
                ok.setStatedValue(Boolean.TRUE);
                adapted.setValue(ok);
              }
              adapted.setSourceCode(syntax.encode());
              return adapted;
            })
            .map(KActorsStatement.Assert.Assertion.class::cast)
            .toList());
    return ret;
  }

  private KActorsStatement.Verb adaptVerb(
      ActionStatementSyntax.Verb verbStatement,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {

    var ret = new KActorsStatementImpl.VerbImpl();
    setParsingData(verbStatement, ret, behavior.getUrn(), behavior.getProjectName());
    var declaration = verbStatement.getName().split("\\.");
    var reactorName = declaration.length == 1 ? "self" : declaration[0];
    ret.setRecipient(reactorName);
    ret.setMessage(declaration[declaration.length - 1]);

    // cannot enforce argument mapping at this stage
    var arguments = adaptArguments(verbStatement.getArguments(), behavior, action, notifications);
    for (var argument : arguments.entrySet()) {
      if (argument.getKey() != null
          && (argument.getKey().startsWith(":")
              || argument.getKey().startsWith("+")
              || argument.getKey().startsWith("!"))) {
        String metadataKey = argument.getKey().substring(1);
        Object metadataValue =
            argument.getKey().startsWith("+")
                ? Boolean.TRUE
                : argument.getKey().startsWith("!") ? Boolean.FALSE : argument.getValue();
        ret.getArguments().put(metadataKey, metadataValue);
        if (ret.getArguments() instanceof KActorsArgumentsImpl implementation) {
          implementation.getMetadataKeys().add(metadataKey);
        }
      } else if (argument.getKey() != null && argument.getKey().startsWith("_")) {
        ret.getArguments().putUnnamed(argument.getValue());
      } else {
        ret.getArguments().put(argument.getKey(), argument.getValue());
      }
    }

    for (var match : verbStatement.getMatches()) {
      var m = new KActorsStatementImpl.VerbImpl.MatchActionImpl();
      setParsingData(match, m, behavior.getUrn(), behavior.getProjectName());
      m.setMatchCriterion(
          match.getMatchCondition() == null
              ? null
              : adaptKActorsValue(
                  match.getMatchCondition(),
                  behavior.getUrn(),
                  behavior.getProjectName(),
                  notifications));
      m.setActionOnMatch(
          adaptActionStatement(match.getStatement(), behavior, action, notifications));
      m.getVariables().addAll(match.getReactorVariables());
      m.setCaptureAs(match.getCaptureAs());
      ret.getActions().add(m);
    }

    return ret;
  }

  private KActorsStatement.Switch adaptSwitch(
      ActionStatementSyntax.Switch verbStatement,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {

    var ret = new KActorsStatementImpl.SwitchImpl();
    setParsingData(verbStatement, ret, behavior.getUrn(), behavior.getProjectName());
    ret.setValue(
        verbStatement.getValue() == null
            ? null
            : adaptKActorsValue(
                verbStatement.getValue(),
                behavior.getUrn(),
                behavior.getProjectName(),
                notifications));
    ret.setFunction(
        verbStatement.getFunction() == null
            ? null
            : adaptVerb(verbStatement.getFunction(), behavior, action, notifications));
    ret.setAdaptedBehaviorUrn(verbStatement.getCastToBehavior());

    for (var match : verbStatement.getMatches()) {
      var m = new KActorsStatementImpl.VerbImpl.MatchActionImpl();
      setParsingData(match, m, behavior.getUrn(), behavior.getProjectName());
      m.setMatchCriterion(
          match.getMatchCondition() == null
              ? null
              : adaptKActorsValue(
                  match.getMatchCondition(),
                  behavior.getUrn(),
                  behavior.getProjectName(),
                  notifications));
      m.setActionOnMatch(
          adaptActionStatement(match.getStatement(), behavior, action, notifications));
      m.getVariables().addAll(match.getReactorVariables());
      m.setCaptureAs(match.getCaptureAs());
      ret.getCases().add(m);
    }

    return ret;
  }

  private String reflectedCastToBehavior(Object statement) {
    if (statement == null) {
      return null;
    }
    try {
      Object value = statement.getClass().getMethod("getCastToBehavior").invoke(statement);
      return value == null ? null : value.toString();
    } catch (ReflectiveOperationException ignored) {
      return null;
    }
  }

  /**
   * Adapt call arguments without flattening executable values into parser beans or strings.
   *
   * <p>The syntax API historically declared every entry as a {@link ValueSyntax}. Newer grammar
   * versions also place a {@link ActionStatementSyntax.Verb} or {@link
   * ActionStatementSyntax.Switch} in the same erased pair. Keep the wildcard boundary here so this
   * module remains binary-compatible with both syntax APIs while the semantic side always receives
   * either a {@link KActorsValue} or a serializable {@link KActorsStatement.CallArgument} bean.
   */
  private Map<String, Object> adaptArguments(
      Map<String, ? extends org.eclipse.xtext.util.Pair<?, String>> arguments,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    return arguments.entrySet().stream()
        .map(entry ->
            new AbstractMap.SimpleEntry<>(
                entry.getKey(),
                entry.getKey() != null && entry.getKey().startsWith("+")
                    ? Boolean.TRUE
                    : entry.getKey() != null && entry.getKey().startsWith("!")
                        ? Boolean.FALSE
                        : adaptArgument(
                            entry.getValue().getFirst(),
                            entry.getValue().getSecond(),
                            behavior,
                            action,
                            notifications)))
        .collect(
            Collectors.toMap(
                Map.Entry::getKey,
                Map.Entry::getValue,
                (left, right) -> right,
                LinkedHashMap::new));
  }

  private Object adaptArgument(
      Object syntax,
      String castToBehavior,
      KActorsBehavior behavior,
      KActorsAction action,
      List<Notification> notifications) {
    if (syntax instanceof ValueSyntax value) {
      return adaptKActorsValue(value, behavior.getUrn(), behavior.getProjectName(), notifications);
    }
    var ret = new KActorsStatementImpl.CallArgumentImpl();
    ret.setAdaptedBehaviorUrn(castToBehavior);
    if (syntax instanceof ActionStatementSyntax.Verb function) {
      ret.setFunction(adaptVerb(function, behavior, action, notifications));
      return ret;
    }
    if (syntax instanceof ActionStatementSyntax.Switch switchStatement) {
      ret.setSwitch(adaptSwitch(switchStatement, behavior, action, notifications));
      return ret;
    }
    notifications.add(
        Notification.error(
            "Unsupported k.Actors call argument "
                + (syntax == null ? "null" : syntax.getClass().getName())));
    return ret;
  }
}
