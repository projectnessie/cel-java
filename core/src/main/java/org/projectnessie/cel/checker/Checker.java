/*
 * Copyright (C) 2021 The Authors of CEL-Java
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.projectnessie.cel.checker;

import static org.projectnessie.cel.checker.CheckerEnv.dynElementType;
import static org.projectnessie.cel.checker.CheckerEnv.getObjectWellKnownType;
import static org.projectnessie.cel.checker.CheckerEnv.isObjectWellKnownType;
import static org.projectnessie.cel.checker.Mapping.newLimitedMapping;
import static org.projectnessie.cel.checker.Mapping.newMapping;
import static org.projectnessie.cel.checker.Types.isDyn;
import static org.projectnessie.cel.checker.Types.isDynOrError;
import static org.projectnessie.cel.checker.Types.kindOf;
import static org.projectnessie.cel.checker.Types.mostGeneral;
import static org.projectnessie.cel.checker.Types.substitute;
import static org.projectnessie.cel.common.Location.NoLocation;
import static org.projectnessie.cel.common.Location.newLocation;

import com.google.api.expr.v1alpha1.CheckedExpr;
import com.google.api.expr.v1alpha1.Constant;
import com.google.api.expr.v1alpha1.Constant.ConstantKindCase;
import com.google.api.expr.v1alpha1.Decl;
import com.google.api.expr.v1alpha1.Decl.FunctionDecl.Overload;
import com.google.api.expr.v1alpha1.Decl.IdentDecl;
import com.google.api.expr.v1alpha1.Expr;
import com.google.api.expr.v1alpha1.Expr.Call;
import com.google.api.expr.v1alpha1.Expr.Comprehension;
import com.google.api.expr.v1alpha1.Expr.CreateList;
import com.google.api.expr.v1alpha1.Expr.CreateStruct;
import com.google.api.expr.v1alpha1.Expr.CreateStruct.Entry;
import com.google.api.expr.v1alpha1.Expr.Ident;
import com.google.api.expr.v1alpha1.Expr.Select;
import com.google.api.expr.v1alpha1.Reference;
import com.google.api.expr.v1alpha1.SourceInfo;
import com.google.api.expr.v1alpha1.Type;
import com.google.api.expr.v1alpha1.Type.MapType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.projectnessie.cel.OperationAbortedException.Phase;
import org.projectnessie.cel.checker.Mapping.TypeSizeException;
import org.projectnessie.cel.checker.Types.Kind;
import org.projectnessie.cel.common.Location;
import org.projectnessie.cel.common.Source;
import org.projectnessie.cel.common.containers.Container;
import org.projectnessie.cel.common.operators.Operator;
import org.projectnessie.cel.common.types.Err.ErrException;
import org.projectnessie.cel.common.types.ref.FieldType;
import org.projectnessie.cel.internal.OperationCheckpoints;
import org.projectnessie.cel.internal.OperationController;
import org.projectnessie.cel.parser.Parser.ParseResult;

/**
 * Low-level CEL type checker.
 *
 * <p>Applications normally use {@link org.projectnessie.cel.Env#check(org.projectnessie.cel.Ast)}.
 * Direct callers must provide a successful parse result and a fully configured {@link CheckerEnv}.
 * One {@link CheckResult} contains the checked protobuf expression and any type diagnostics.
 */
public final class Checker {

  /** Standard CEL declarations installed by a standard checker environment. */
  public static final List<Decl> StandardDeclarations = Standard.makeStandardDeclarations();

  private CheckerEnv env;
  private final TypeErrors errors;
  private final Mapping mappings;
  private int freeTypeVarCounter;
  private final SourceInfo sourceInfo;
  private final OperationController controller;
  private final Map<Long, Type> types = new HashMap<>();
  private final Map<Long, Reference> references = new HashMap<>();
  private final Map<String, FieldType> fieldTypes = new HashMap<>();

  /** The expression that is being checked. */
  private long currentId;

  private Checker(
      CheckerEnv env,
      TypeErrors errors,
      Mapping mappings,
      int freeTypeVarCounter,
      SourceInfo sourceInfo) {
    this.env = env;
    this.errors = errors;
    this.mappings = mappings;
    this.freeTypeVarCounter = freeTypeVarCounter;
    this.sourceInfo = sourceInfo;
    this.controller = OperationCheckpoints.currentController();
  }

  /** Result of one low-level type-check operation. */
  public static final class CheckResult {
    private final CheckedExpr expr;
    private final TypeErrors errors;

    private CheckResult(CheckedExpr expr, TypeErrors errors) {
      this.expr = expr;
      this.errors = errors;
    }

    /** Returns the checked expression produced by the checker. */
    public CheckedExpr getCheckedExpr() {
      return expr;
    }

    /** Returns the type-checking diagnostics. */
    public TypeErrors getErrors() {
      return errors;
    }

    /** Returns whether type checking produced at least one error diagnostic. */
    public boolean hasErrors() {
      return errors.hasErrors();
    }

    @Override
    public String toString() {
      return "CheckResult{" + "expr=" + expr + ", errors=" + errors + '}';
    }
  }

  /**
   * Type-checks a successfully parsed expression.
   *
   * <p>The checker environment supplies the container, type provider, variables, functions, and
   * overloads. Callers must inspect {@link CheckResult#hasErrors()} before using the checked
   * expression to create a program.
   *
   * @param parsedExpr successful parse result with a non-null expression
   * @param source source used to render diagnostics
   * @param env fully configured checker environment
   * @return checked expression and diagnostics
   */
  public static CheckResult Check(ParseResult parsedExpr, Source source, CheckerEnv env) {
    TypeErrors errors = new TypeErrors(source);
    Checker c = new Checker(env, errors, newLimitedMapping(), 0, parsedExpr.getSourceInfo());

    Expr.Builder b = parsedExpr.getExpr().toBuilder();
    Map<Long, Type> m = new HashMap<>();
    try {
      c.check(b);
      c.finalTypes(m);
    } catch (TypeSizeException e) {
      errors.reportError(c.locationByID(c.currentId), "%s", e.getMessage());
    }

    CheckedExpr checkedExpr =
        CheckedExpr.newBuilder()
            .setExpr(b)
            .setSourceInfo(parsedExpr.getSourceInfo())
            .putAllTypeMap(m)
            .putAllReferenceMap(c.references)
            .build();

    return new CheckResult(checkedExpr, errors);
  }

  /**
   * Walk over the final type map substituting any type parameters either by their bound value or by
   * DYN.
   */
  private void finalTypes(Map<Long, Type> target) {
    // Many expressions can have the same type, for example all references to a variable.
    Map<Type, Type> substituted = new IdentityHashMap<>();
    types.forEach(
        (id, type) -> {
          controller.checkpoint(Phase.CHECK);
          currentId = id;
          Type finalType = substituted.get(type);
          if (finalType == null) {
            finalType = substitute(mappings, type, true);
            substituted.put(type, finalType);
          }
          target.put(id, finalType);
        });
  }

  void check(Expr.Builder e) {
    controller.checkpoint(Phase.CHECK);
    long parentId = currentId;
    currentId = e.getId();
    checkExpr(e);
    currentId = parentId;
  }

  private void checkExpr(Expr.Builder e) {
    switch (e.getExprKindCase()) {
      case CONST_EXPR:
        Constant literal = e.getConstExpr();
        switch (literal.getConstantKindCase()) {
          case BOOL_VALUE:
            checkBoolLiteral(e);
            return;
          case BYTES_VALUE:
            checkBytesLiteral(e);
            return;
          case DOUBLE_VALUE:
            checkDoubleLiteral(e);
            return;
          case INT64_VALUE:
            checkInt64Literal(e);
            return;
          case NULL_VALUE:
            checkNullLiteral(e);
            return;
          case STRING_VALUE:
            checkStringLiteral(e);
            return;
          case UINT64_VALUE:
            checkUint64Literal(e);
            return;
        }
        throw new IllegalArgumentException(
            String.format("Unrecognized ast type: %s", e.getClass().getName()));
      case IDENT_EXPR:
        checkIdent(e);
        return;
      case SELECT_EXPR:
        checkSelect(e);
        return;
      case CALL_EXPR:
        checkCall(e);
        return;
      case LIST_EXPR:
        checkCreateList(e);
        return;
      case STRUCT_EXPR:
        checkCreateStruct(e);
        return;
      case COMPREHENSION_EXPR:
        checkComprehension(e);
        return;
      default:
        throw new IllegalArgumentException(
            String.format("Unrecognized ast type: %s", e.getClass().getName()));
    }
  }

  void checkInt64Literal(Expr.Builder e) {
    setType(e, Decls.Int);
  }

  void checkUint64Literal(Expr.Builder e) {
    setType(e, Decls.Uint);
  }

  void checkStringLiteral(Expr.Builder e) {
    setType(e, Decls.String);
  }

  void checkBytesLiteral(Expr.Builder e) {
    setType(e, Decls.Bytes);
  }

  void checkDoubleLiteral(Expr.Builder e) {
    setType(e, Decls.Double);
  }

  void checkBoolLiteral(Expr.Builder e) {
    setType(e, Decls.Bool);
  }

  void checkNullLiteral(Expr.Builder e) {
    setType(e, Decls.Null);
  }

  void checkIdent(Expr.Builder e) {
    Ident.Builder identExpr = e.getIdentExprBuilder();
    // Check to see if the identifier is declared.
    Decl ident = env.lookupIdent(identExpr.getName());
    if (ident != null) {
      setType(e, ident.getIdent().getType());
      String identName =
          identExpr.getName().startsWith(".") ? "." + ident.getName() : ident.getName();
      setReference(e, newIdentReference(identName, ident.getIdent().getValue()));
      // Overwrite the identifier with its fully qualified name.
      identExpr.setName(identName);
      return;
    }

    setType(e, Decls.Error);
    errors.undeclaredReference(location(e), env.container.name(), identExpr.getName());
  }

  void checkSelect(Expr.Builder e) {
    Select.Builder sel = e.getSelectExprBuilder();
    // Before traversing down the tree, try to interpret as qualified name.
    String qname = Container.toQualifiedName(e.build());
    if (qname != null && !isQualifiedLocalVariableSelection(sel.getOperandBuilder())) {
      Decl ident = env.lookupIdent(qname);
      if (ident != null) {
        if (sel.getTestOnly()) {
          errors.expressionDoesNotSelectField(location(e));
          setType(e, Decls.Bool);
          return;
        }
        // Rewrite the node to be a variable reference to the resolved fully-qualified
        // variable name.
        setType(e, ident.getIdent().getType());
        setReference(e, newIdentReference(ident.getName(), ident.getIdent().getValue()));
        String identName = ident.getName();
        e.getIdentExprBuilder().setName(identName);
        return;
      }
    }

    Type resultType = checkSelectField(e, sel.getOperandBuilder(), sel.getField(), false);
    if (sel.getTestOnly()) {
      resultType = Decls.Bool;
    }
    setType(e, resultType);
  }

  private Type checkSelectField(
      Expr.Builder e, Expr.Builder operand, String field, boolean optionalSelect) {
    // Interpret as field selection, first traversing down the operand.
    check(operand);

    Type targetType = getType(operand);
    boolean optionalOperand = isOptionalType(targetType);
    if (optionalOperand) {
      targetType = optionalValueType(targetType);
    }
    // Assume error type by default as most types do not support field selection.
    Type resultType = Decls.Error;
    switch (kindOf(targetType)) {
      case kindMap:
        // Maps yield their value type as the selection result type.
        MapType mapType = targetType.getMapType();
        resultType = mapType.getValueType();
        break;
      case kindObject:
        // Objects yield their field type declaration as the selection result type, but only if
        // the field is defined.
        FieldType fieldType = lookupFieldType(location(e), targetType.getMessageType(), field);
        if (fieldType != null) {
          resultType = fieldType.type;
        }
        break;
      case kindAbstract:
        errors.typeDoesNotSupportFieldSelection(location(e), targetType);
        break;
      case kindTypeParam:
        // Set the operand type to DYN to prevent assignment to a potentionally incorrect type
        // at a later point in type-checking. The isAssignable call will update the type
        // substitutions for the type param under the covers.
        isAssignable(Decls.Dyn, targetType);
        // Also, set the result type to DYN.
        resultType = Decls.Dyn;
        break;
      default:
        // Dynamic / error values are treated as DYN type. Errors are handled this way as well
        // in order to allow forward progress on the check.
        if (isDynOrError(targetType)) {
          resultType = Decls.Dyn;
        } else {
          errors.typeDoesNotSupportFieldSelection(location(e), targetType);
        }
        break;
    }
    if (optionalOperand || optionalSelect) {
      return Decls.newAbstractType("optional_type", Collections.singletonList(resultType));
    }
    return resultType;
  }

  private static boolean isOptionalType(Type type) {
    return type != null
        && type.hasAbstractType()
        && "optional_type".equals(type.getAbstractType().getName());
  }

  private boolean isQualifiedLocalVariableSelection(Expr.Builder e) {
    if (e.getExprKindCase() == Expr.ExprKindCase.IDENT_EXPR) {
      return env.hasLocalIdent(e.getIdentExpr().getName());
    }
    if (e.getExprKindCase() == Expr.ExprKindCase.SELECT_EXPR) {
      return isQualifiedLocalVariableSelection(e.getSelectExprBuilder().getOperandBuilder());
    }
    return false;
  }

  void checkCall(Expr.Builder e) {
    // Note: similar logic exists within the `interpreter/planner.go`. If making changes here
    // please consider the impact on planner.go and consolidate implementations or mirror code
    // as appropriate.
    Call.Builder call = e.getCallExprBuilder();
    List<Expr.Builder> args = call.getArgsBuilderList();
    String fnName = call.getFunction();

    if (fnName.equals(Operator.OptionalSelect.id)) {
      Decl fn = env.lookupFunction(fnName);
      if (fn == null) {
        for (Expr.Builder arg : args) {
          check(arg);
        }
        errors.undeclaredReference(location(e), env.container.name(), fnName);
        setType(e, Decls.Error);
        return;
      }
      checkOptionalSelect(e, call, args);
      return;
    }

    // Traverse arguments.
    for (Expr.Builder arg : args) {
      check(arg);
    }

    // Regular static call with simple name.
    if (call.getTarget() == Expr.getDefaultInstance()) {
      // Check for the existence of the function.
      Decl fn = env.lookupFunction(fnName);
      if (fn == null) {
        errors.undeclaredReference(location(e), env.container.name(), fnName);
        setType(e, Decls.Error);
        return;
      }
      // Overwrite the function name with its fully qualified resolved name.
      call.setFunction(fn.getName());
      // Check to see whether the overload resolves.
      resolveOverloadOrError(location(e), e, fn, null, args);
      return;
    }

    // If a receiver 'target' is present, it may either be a receiver function, or a namespaced
    // function, but not both. Given a.b.c() either a.b.c is a function or c is a function with
    // target a.b.
    //
    // Check whether the target is a namespaced function name.
    Expr.Builder target = call.getTargetBuilder();
    String qualifiedPrefix = Container.toQualifiedName(target.build());
    if (qualifiedPrefix != null) {
      String maybeQualifiedName = qualifiedPrefix + "." + fnName;
      Decl fn = env.lookupFunction(maybeQualifiedName);
      if (fn != null) {
        // The function name is namespaced and so preserving the target operand would
        // be an inaccurate representation of the desired evaluation behavior.
        // Overwrite with fully-qualified resolved function name sans receiver target.
        call.clearTarget().setFunction(fn.getName());
        resolveOverloadOrError(location(e), e, fn, null, args);
        return;
      }
    }

    // Regular instance call.
    check(target);
    // Overwrite with fully-qualified resolved function name sans receiver target.
    Decl fn = env.lookupFunction(fnName);
    // Function found, attempt overload resolution.
    if (fn != null) {
      resolveOverloadOrError(location(e), e, fn, target, args);
      return;
    }
    // Function name not declared, record error.
    errors.undeclaredReference(location(e), env.container.name(), fnName);
    setType(e, Decls.Error);
  }

  private void checkOptionalSelect(Expr.Builder e, Call.Builder call, List<Expr.Builder> args) {
    if (call.getTarget() != Expr.getDefaultInstance() || args.size() != 2) {
      errors.noMatchingOverload(location(e), call.getFunction(), List.of(), false);
      setType(e, Decls.Error);
      return;
    }

    Expr.Builder field = args.get(1);
    check(field);
    if (field.getExprKindCase() != Expr.ExprKindCase.CONST_EXPR
        || field.getConstExpr().getConstantKindCase() != Constant.ConstantKindCase.STRING_VALUE) {
      errors.typeMismatch(location(field), Decls.String, getType(field));
      setType(e, Decls.Error);
      return;
    }

    Type resultType = checkSelectField(e, args.get(0), field.getConstExpr().getStringValue(), true);
    setType(e, resultType);
    setReference(e, newFunctionReference(Collections.singletonList("optional_select")));
  }

  void resolveOverloadOrError(
      Location loc, Expr.Builder e, Decl fn, Expr.Builder target, List<Expr.Builder> args) {
    // Attempt to resolve the overload.
    OverloadResolution resolution = resolveOverload(loc, fn, target, args);
    // No such overload, error noted in the resolveOverload call, type recorded here.
    if (resolution == null) {
      setType(e, Decls.Error);
      return;
    }
    // Overload found.
    setType(e, resolution.type);
    setReference(e, resolution.reference);
  }

  OverloadResolution resolveOverload(
      Location loc, Decl fn, Expr.Builder target, List<Expr.Builder> args) {

    List<Type> argTypes = new ArrayList<>();
    if (target != null) {
      Type argType = getType(target);
      if (argType == null) {
        throw new ErrException("Could not resolve type for target '%s'", target);
      }
      argTypes.add(argType);
    }
    for (int i = 0; i < args.size(); i++) {
      Expr.Builder arg = args.get(i);
      Type argType = getType(arg);
      if (argType == null) {
        throw new ErrException("Could not resolve type for argument %d '%s'", i, arg);
      }
      argTypes.add(argType);
    }

    Type resultType = null;
    Reference checkedRef = null;
    for (Overload overload : fn.getFunction().getOverloadsList()) {
      if ((target == null && overload.getIsInstanceFunction())
          || (target != null && !overload.getIsInstanceFunction())) {
        // not a compatible call style.
        continue;
      }
      if (overload.getParamsCount() != argTypes.size()) {
        // not a compatible arity.
        continue;
      }

      Type overloadType = Decls.newFunctionType(overload.getResultType(), overload.getParamsList());
      Set<String> typeParams = collectOverloadTypeParams(overload);
      if (!typeParams.isEmpty()) {
        // Instantiate overload's type with fresh type variables.
        Mapping substitutions = newMapping();
        for (String typePar : typeParams) {
          substitutions.add(Decls.newTypeParamType(typePar), newTypeVar());
        }
        overloadType = substitute(substitutions, overloadType, false);
      }

      List<Type> candidateArgTypes = overloadType.getFunction().getArgTypesList();
      if (isAssignableList(argTypes, candidateArgTypes)) {
        if (checkedRef == null) {
          checkedRef = newFunctionReference(Collections.singletonList(overload.getOverloadId()));
        } else {
          checkedRef = checkedRef.toBuilder().addOverloadId(overload.getOverloadId()).build();
        }

        // First matching overload, determines result type.
        Type fnResultType = substitute(mappings, overloadType.getFunction().getResultType(), false);
        if (resultType == null) {
          resultType = fnResultType;
        } else if (!isDyn(resultType) && !fnResultType.equals(resultType)) {
          resultType = Decls.Dyn;
        }
      }
    }

    if (resultType == null) {
      errors.noMatchingOverload(loc, fn.getName(), argTypes, target != null);
      // resultType = Decls.Error;
      return null;
    }

    return newResolution(checkedRef, resultType);
  }

  void checkCreateList(Expr.Builder e) {
    CreateList.Builder create = e.getListExprBuilder();
    Type elemType = null;
    boolean[] optionalIndices = new boolean[create.getElementsCount()];
    for (int index : create.getOptionalIndicesList()) {
      optionalIndices[index] = true;
    }
    for (int i = 0; i < create.getElementsBuilderList().size(); i++) {
      Expr.Builder el = create.getElementsBuilderList().get(i);
      check(el);
      Type type = getType(el);
      if (optionalIndices[i]) {
        type = unwrapOptionalEntry(location(el), type);
      }
      elemType = joinTypes(location(el), elemType, type);
    }
    if (elemType == null) {
      // If the list is empty, assign free type var to elem type.
      elemType = newTypeVar();
    }
    setType(e, Decls.newListType(elemType));
  }

  void checkCreateStruct(Expr.Builder e) {
    CreateStruct.Builder str = e.getStructExprBuilder();
    if (!str.getMessageName().isEmpty()) {
      checkCreateMessage(e);
    } else {
      checkCreateMap(e);
    }
  }

  void checkCreateMap(Expr.Builder e) {
    CreateStruct.Builder mapVal = e.getStructExprBuilder();
    Type keyType = null;
    Type valueType = null;
    for (Entry.Builder ent : mapVal.getEntriesBuilderList()) {
      Expr.Builder key = ent.getMapKeyBuilder();
      check(key);
      keyType = joinTypes(location(key), keyType, getType(key));

      Expr.Builder val = ent.getValueBuilder();
      check(val);
      Type type = getType(val);
      if (ent.getOptionalEntry()) {
        type = unwrapOptionalEntry(location(val), type);
      }
      valueType = joinTypes(location(val), valueType, type);
    }
    if (keyType == null) {
      // If the map is empty, assign free type variables to typeKey and value type.
      keyType = newTypeVar();
      valueType = newTypeVar();
    }
    setType(e, Decls.newMapType(keyType, valueType));
  }

  void checkCreateMessage(Expr.Builder e) {
    CreateStruct.Builder msgVal = e.getStructExprBuilder();
    // Determine the type of the message.
    Type messageType = Decls.Error;
    Decl decl = env.lookupIdent(msgVal.getMessageName());
    if (decl == null) {
      errors.undeclaredReference(location(e), env.container.name(), msgVal.getMessageName());
      setType(e, Decls.Error);
      return;
    }
    // Ensure the type name is fully qualified in the AST.
    msgVal.setMessageName(decl.getName());
    setReference(e, newIdentReference(decl.getName(), null));
    IdentDecl ident = decl.getIdent();
    Types.Kind identKind = kindOf(ident.getType());
    if (identKind != Kind.kindError) {
      if (identKind != Kind.kindType) {
        errors.notAType(location(e), ident.getType());
      } else {
        messageType = ident.getType().getType();
        if (kindOf(messageType) != Kind.kindObject) {
          errors.notAMessageType(location(e), messageType);
          messageType = Decls.Error;
        }
      }
    }
    if (isObjectWellKnownType(messageType)) {
      setType(e, getObjectWellKnownType(messageType));
    } else {
      setType(e, messageType);
    }

    // Check the field initializers.
    for (Entry.Builder ent : msgVal.getEntriesBuilderList()) {
      String field = ent.getFieldKey();
      Expr.Builder value = ent.getValueBuilder();
      check(value);

      Type fieldType = Decls.Error;
      FieldType t = lookupFieldType(locationByID(ent.getId()), messageType.getMessageType(), field);
      if (t != null) {
        fieldType = t.type;
      }
      Type valueType = getType(value);
      if (ent.getOptionalEntry()) {
        valueType = unwrapOptionalEntry(location(value), valueType);
      }
      if (!isAssignable(fieldType, valueType)) {
        errors.fieldTypeMismatch(locationByID(ent.getId()), field, fieldType, getType(value));
      }
    }
  }

  private static Type optionalValueType(Type type) {
    if (!isOptionalType(type) || type.getAbstractType().getParameterTypesCount() == 0) {
      return null;
    }
    return type.getAbstractType().getParameterTypes(0);
  }

  private Type unwrapOptionalEntry(Location location, Type type) {
    Type unwrapped = optionalValueType(type);
    if (unwrapped != null || isDyn(type)) {
      return unwrapped != null ? unwrapped : type;
    }
    errors.typeMismatch(
        location, Decls.newAbstractType("optional_type", Collections.singletonList(type)), type);
    return type;
  }

  void checkComprehension(Expr.Builder e) {
    Comprehension.Builder comp = e.getComprehensionExprBuilder();
    check(comp.getIterRangeBuilder());
    check(comp.getAccuInitBuilder());
    Type accuType = getType(comp.getAccuInitBuilder());
    Type rangeType = getType(comp.getIterRangeBuilder());
    Type varType;
    Type var2Type = null;

    switch (kindOf(rangeType)) {
      case kindList:
        if (comp.getIterVar2().isEmpty()) {
          varType = rangeType.getListType().getElemType();
        } else {
          varType = Decls.Int;
          var2Type = rangeType.getListType().getElemType();
        }
        break;
      case kindMap:
        // Ranges over the keys.
        varType = rangeType.getMapType().getKeyType();
        if (!comp.getIterVar2().isEmpty()) {
          var2Type = rangeType.getMapType().getValueType();
        }
        break;
      case kindDyn:
      case kindError:
      case kindTypeParam:
        // Set the range type to DYN to prevent assignment to a potentionally incorrect type
        // at a later point in type-checking. The isAssignable call will update the type
        // substitutions for the type param under the covers.
        isAssignable(Decls.Dyn, rangeType);
        // Set the range iteration variable to type DYN as well.
        varType = Decls.Dyn;
        if (!comp.getIterVar2().isEmpty()) {
          var2Type = Decls.Dyn;
        }
        break;
      default:
        errors.notAComprehensionRange(location(comp.getIterRangeBuilder()), rangeType);
        varType = Decls.Error;
        if (!comp.getIterVar2().isEmpty()) {
          var2Type = Decls.Error;
        }
        break;
    }

    // Create a scope for the comprehension since it has a local accumulation variable.
    // This scope will contain the accumulation variable used to compute the result.
    env = env.enterScope();
    env.add(Decls.newVar(comp.getAccuVar(), accuType));
    // Create a block scope for the loop.
    env = env.enterScope();
    env.add(Decls.newVar(comp.getIterVar(), varType));
    if (!comp.getIterVar2().isEmpty()) {
      if (comp.getIterVar2().equals(comp.getIterVar())) {
        errors.reportError(location(e), "duplicate variable name: %s", comp.getIterVar2());
      } else {
        env.add(Decls.newVar(comp.getIterVar2(), var2Type));
      }
    }
    // Check the variable references in the condition and step.
    check(comp.getLoopConditionBuilder());
    assertType(comp.getLoopConditionBuilder(), Decls.Bool);
    check(comp.getLoopStepBuilder());
    assertType(comp.getLoopStepBuilder(), accuType);
    // Exit the loop's block scope before checking the result.
    env = env.exitScope();
    check(comp.getResultBuilder());
    // Exit the comprehension scope.
    env = env.exitScope();
    setType(e, getType(comp.getResultBuilder()));
  }

  /** Checks compatibility of joined types, and returns the most general common type. */
  Type joinTypes(Location loc, Type previous, Type current) {
    if (previous == null) {
      return current;
    }
    if (isAssignable(previous, current)) {
      return mostGeneral(previous, current);
    }
    if (dynAggregateLiteralElementTypesEnabled()) {
      return Decls.Dyn;
    }
    errors.typeMismatch(loc, previous, current);
    return Decls.Error;
  }

  boolean dynAggregateLiteralElementTypesEnabled() {
    return env.aggLitElemType == dynElementType;
  }

  Type newTypeVar() {
    int id = freeTypeVarCounter;
    freeTypeVarCounter++;
    return Decls.newTypeParamType(String.format("_var%d", id));
  }

  boolean isAssignable(Type t1, Type t2) {
    return Types.isAssignable(mappings, t1, t2);
  }

  boolean isAssignableList(List<Type> l1, List<Type> l2) {
    return Types.isAssignableList(mappings, l1, l2);
  }

  FieldType lookupFieldType(Location l, String messageType, String fieldName) {
    if (env.provider.findType(messageType) == null) {
      // This should not happen, anyway, report an error.
      errors.unexpectedFailedResolution(l, messageType);
      return null;
    }

    FieldType ft = findFieldType(messageType, fieldName);
    if (ft != null) {
      return ft;
    }

    errors.undefinedField(l, fieldName);
    return null;
  }

  private FieldType findFieldType(String messageType, String fieldName) {
    String key = messageType + '\n' + fieldName;
    FieldType ft = fieldTypes.get(key);
    if (ft != null) {
      return ft;
    }
    ft = env.provider.findFieldType(messageType, fieldName);
    if (ft != null) {
      fieldTypes.put(key, ft);
    }
    return ft;
  }

  void setType(Expr.Builder e, Type t) {
    Type old = types.get(e.getId());
    if (old != null && !old.equals(t)) {
      throw new IllegalStateException(
          String.format(
              "(Incompatible) Type already exists for expression: %s(%d) old:%s, new:%s",
              e, e.getId(), old, t));
    }
    types.put(e.getId(), t);
  }

  Type getType(Expr.Builder e) {
    return substitute(mappings, types.get(e.getId()), false);
  }

  void setReference(Expr.Builder e, Reference r) {
    Reference old = references.get(e.getId());
    if (old != null && !old.equals(r)) {
      throw new IllegalStateException(
          String.format(
              "Reference already exists for expression: %s(%d) old:%s, new:%s",
              e, e.getId(), old, r));
    }
    references.put(e.getId(), r);
  }

  void assertType(Expr.Builder e, Type t) {
    if (!isAssignable(t, getType(e))) {
      errors.typeMismatch(location(e), t, getType(e));
    }
  }

  static final class OverloadResolution {
    final Reference reference;
    final Type type;

    public OverloadResolution(Reference reference, Type type) {
      this.reference = reference;
      this.type = type;
    }
  }

  static OverloadResolution newResolution(Reference checkedRef, Type t) {
    return new OverloadResolution(checkedRef, t);
  }

  private static Set<String> collectOverloadTypeParams(Overload overload) {
    Set<String> typeParams = new LinkedHashSet<>(overload.getTypeParamsList());
    overload.getParamsList().forEach(type -> collectTypeParams(type, typeParams));
    collectTypeParams(overload.getResultType(), typeParams);
    return typeParams;
  }

  private static void collectTypeParams(Type type, Set<String> typeParams) {
    switch (kindOf(type)) {
      case kindTypeParam:
        typeParams.add(type.getTypeParam());
        return;
      case kindAbstract:
        type.getAbstractType()
            .getParameterTypesList()
            .forEach(t -> collectTypeParams(t, typeParams));
        return;
      case kindFunction:
        type.getFunction().getArgTypesList().forEach(t -> collectTypeParams(t, typeParams));
        collectTypeParams(type.getFunction().getResultType(), typeParams);
        return;
      case kindList:
        collectTypeParams(type.getListType().getElemType(), typeParams);
        return;
      case kindMap:
        MapType mapType = type.getMapType();
        collectTypeParams(mapType.getKeyType(), typeParams);
        collectTypeParams(mapType.getValueType(), typeParams);
        return;
      case kindType:
        if (type.getType() != Type.getDefaultInstance()) {
          collectTypeParams(type.getType(), typeParams);
        }
        return;
      default:
    }
  }

  Location location(Expr.Builder e) {
    return locationByID(e.getId());
  }

  Location locationByID(long id) {
    Map<Long, Integer> positions = sourceInfo.getPositionsMap();
    int line = 1;
    Integer offset = positions.get(id);
    if (offset != null) {
      int col = offset;
      for (Integer lineOffset : sourceInfo.getLineOffsetsList()) {
        if (lineOffset <= offset) {
          line++;
          col = offset - lineOffset;
        } else {
          break;
        }
      }
      return newLocation(line, col);
    }
    return NoLocation;
  }

  static Reference newIdentReference(String name, Constant value) {
    Reference.Builder refBuilder = Reference.newBuilder().setName(name);
    if (value != null && value.getConstantKindCase() != ConstantKindCase.CONSTANTKIND_NOT_SET) {
      refBuilder = refBuilder.setValue(value);
    }
    return refBuilder.build();
  }

  static Reference newFunctionReference(List<String> overloads) {
    return Reference.newBuilder().addAllOverloadId(overloads).build();
  }
}
