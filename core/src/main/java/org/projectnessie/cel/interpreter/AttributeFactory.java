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
package org.projectnessie.cel.interpreter;

import static org.projectnessie.cel.common.types.BoolT.False;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.DoubleT.doubleOf;
import static org.projectnessie.cel.common.types.Err.ErrException;
import static org.projectnessie.cel.common.types.Err.indexOutOfBoundsException;
import static org.projectnessie.cel.common.types.Err.isError;
import static org.projectnessie.cel.common.types.Err.maybeNoSuchOverloadErr;
import static org.projectnessie.cel.common.types.Err.newErr;
import static org.projectnessie.cel.common.types.Err.noSuchAttributeException;
import static org.projectnessie.cel.common.types.Err.noSuchKey;
import static org.projectnessie.cel.common.types.Err.noSuchOverload;
import static org.projectnessie.cel.common.types.Err.throwErrorAsIllegalStateException;
import static org.projectnessie.cel.common.types.IntT.intOf;
import static org.projectnessie.cel.common.types.NullT.NullValue;
import static org.projectnessie.cel.common.types.StringT.stringOf;
import static org.projectnessie.cel.common.types.Types.boolOf;
import static org.projectnessie.cel.common.types.UintT.uintOf;
import static org.projectnessie.cel.common.types.UnknownT.isUnknown;
import static org.projectnessie.cel.common.types.Util.isUnknownOrError;
import static org.projectnessie.cel.interpreter.AttributeFactory.newQualifierStatic;
import static org.projectnessie.cel.interpreter.AttributeFactory.refResolve;
import static org.projectnessie.cel.interpreter.Coster.costOf;

import com.google.api.expr.v1alpha1.Type;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.projectnessie.cel.common.ULong;
import org.projectnessie.cel.common.containers.Container;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.common.types.IntT;
import org.projectnessie.cel.common.types.ref.FieldType;
import org.projectnessie.cel.common.types.ref.TypeAdapter;
import org.projectnessie.cel.common.types.ref.TypeProvider;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.common.types.traits.Indexer;
import org.projectnessie.cel.common.types.traits.Lister;
import org.projectnessie.cel.common.types.traits.Mapper;
import org.projectnessie.cel.interpreter.AttributeFactory.Attribute;
import org.projectnessie.cel.interpreter.AttributeFactory.ConstantQualifier;
import org.projectnessie.cel.interpreter.AttributeFactory.ConstantQualifierEquator;
import org.projectnessie.cel.interpreter.AttributeFactory.NamespacedAttribute;
import org.projectnessie.cel.interpreter.AttributeFactory.Qualifier;
import org.projectnessie.cel.interpreter.AttributeFactory.ValQualifier;
import org.projectnessie.cel.interpreter.AttributePattern.QualifierValueEquator;

/**
 * Creates variable attributes and field/index qualifiers for low-level evaluation plans.
 *
 * <p>Attributes resolve activation bindings and then apply qualifiers in expression order. Factory
 * instances retain the configured container, adapter, and provider and are intended to be
 * configured as part of interpreter construction.
 */
public interface AttributeFactory {
  /**
   * AbsoluteAttribute creates an attribute that refers to a top-level variable name.
   *
   * <p>Checked expressions generate absolute attribute with a single name. Parse-only expressions
   * may have more than one possible absolute identifier when the expression is created within a
   * container, e.g. package or namespace.
   *
   * <p>When there is more than one name supplied to the AbsoluteAttribute call, the names must be
   * in CEL's namespace resolution order. The name arguments provided here are returned in the same
   * order as they were provided by the NamespacedAttribute CandidateVariableNames method.
   */
  NamespacedAttribute absoluteAttribute(long id, String... names);

  /**
   * ConditionalAttribute creates an attribute with two Attribute branches, where the Attribute that
   * is resolved depends on the boolean evaluation of the input 'expr'.
   */
  Attribute conditionalAttribute(long id, Interpretable expr, Attribute t, Attribute f);

  /**
   * MaybeAttribute creates an attribute that refers to either a field selection or a namespaced
   * variable name.
   *
   * <p>Only expressions which have not been type-checked may generate oneof attributes.
   */
  Attribute maybeAttribute(long id, String name);

  /**
   * RelativeAttribute creates an attribute whose value is a qualification of a dynamic computation
   * rather than a static variable reference.
   */
  Attribute relativeAttribute(long id, Interpretable operand);

  /**
   * NewQualifier creates a qualifier on the target object with a given value.
   *
   * <p>The 'val' may be an Attribute or any proto-supported map key type: bool, int, string, uint.
   *
   * <p>The qualifier may consider the object type being qualified, if present. If absent, the
   * qualification should be considered dynamic and the qualification should still work, though it
   * may be sub-optimal.
   */
  Qualifier newQualifier(Type objType, long qualID, Object val);

  /** Field-selection or index operation associated with an expression identifier. */
  interface Qualifier {
    /** ID where the qualifier appears within an expression. */
    long id();

    /**
     * Qualify performs a qualification, e.g. field selection, on the input object and returns the
     * value or error that results.
     */
    Object qualify(Activation vars, Object obj);
  }

  /** Qualifier whose key or field value is a CEL constant. */
  interface ConstantQualifier extends Qualifier {
    /** Returns the constant CEL qualifier value. */
    Val value();
  }

  /** Constant qualifier that can compare its value without applying the qualifier. */
  interface ConstantQualifierEquator extends QualifierValueEquator, ConstantQualifier {}

  /** Qualifier capable of returning a CEL value directly. */
  interface ValQualifier extends Qualifier {
    /** Applies this qualifier and returns its CEL value or CEL error. */
    Val qualifyToVal(Activation vars, Object obj);
  }

  /**
   * Attribute values are a variable or value with an optional set of qualifiers, such as field,
   * key, or index accesses.
   */
  interface Attribute extends Qualifier {
    /**
     * AddQualifier adds a qualifier on the Attribute or error if the qualification is not a valid
     * qualifier type.
     */
    Attribute addQualifier(Qualifier q);

    /** Resolve returns the value of the Attribute given the current Activation. */
    Object resolve(Activation a);
  }

  /**
   * NamespacedAttribute values are a variable within a namespace, and an optional set of qualifiers
   * such as field, key, or index accesses.
   */
  interface NamespacedAttribute extends Attribute {
    /**
     * CandidateVariableNames returns the possible namespaced variable names for this Attribute in
     * the CEL namespace resolution order.
     */
    String[] candidateVariableNames();

    /** Qualifiers returns the list of qualifiers associated with the Attribute.s */
    List<Qualifier> qualifiers();

    /**
     * Resolves the first candidate available from the activation or type provider.
     *
     * @throws RuntimeException if no candidate resolves or a qualifier cannot be applied
     */
    Object tryResolve(Activation a);
  }

  /**
   * Creates the default attribute factory.
   *
   * <p>The factory resolves names through the supplied container and provider and adapts
   * qualification targets with the supplied adapter.
   */
  static AttributeFactory newAttributeFactory(Container cont, TypeAdapter a, TypeProvider p) {
    return new AttrFactory(cont, a, p);
  }

  static Qualifier newQualifierStatic(TypeAdapter adapter, long id, Object v) {
    if (v instanceof Attribute) {
      return new AttrQualifier(id, (Attribute) v);
    }
    if (v == null) {
      // A variable used as an index can be bound to Java null, which is a CEL null value.
      return new NullQualifier(id, NullValue, adapter);
    }

    Class<?> c = v.getClass();

    if (v instanceof Val val) {
      switch (val.type().typeEnum()) {
        case String:
          return new StringQualifier(id, (String) val.value(), val, adapter);
        case Double:
          return new DoubleQualifier(id, (double) val.value(), val, adapter);
        case Int:
          return new IntQualifier(id, val.intValue(), val, adapter);
        case Uint:
          return new UintQualifier(id, val.intValue(), val, adapter);
        case Bool:
          return new BoolQualifier(id, val.booleanValue(), val, adapter);
        case Null:
          // Not actually a qualifier, but conformance-tests require this, although it's actually an
          // error condition.
          return new NullQualifier(id, val, adapter);
      }
    }

    if (c == String.class) {
      return new StringQualifier(id, (String) v, stringOf((String) v), adapter);
    }
    if (c == ULong.class) {
      long l = ((ULong) v).longValue();
      return new UintQualifier(id, l, uintOf(l), adapter);
    }
    if ((c == Byte.class) || (c == Short.class) || (c == Integer.class) || (c == Long.class)) {
      long i = ((Number) v).longValue();
      return new IntQualifier(id, i, intOf(i), adapter);
    }
    if (c == Double.class) {
      double b = (Double) v;
      return new DoubleQualifier(id, b, doubleOf(b), adapter);
    }
    if (c == Boolean.class) {
      boolean b = (Boolean) v;
      return new BoolQualifier(id, b, boolOf(b), adapter);
    }

    throw new IllegalStateException(
        String.format("invalid qualifier type: %s", v.getClass().getName()));
  }

  /**
   * refResolve attempts to convert the value to a CEL value and then uses reflection methods to try
   * and resolve the qualifier.
   */
  static Val refResolve(TypeAdapter adapter, Val idx, Object obj) {
    Val celVal = adapter.nativeToValue(obj);
    if (celVal instanceof Mapper mapper) {
      Val elem = mapper.find(idx);
      if (elem == null) {
        return noSuchKey(idx);
      }
      return elem;
    }
    if (celVal instanceof Lister list && idx instanceof IntT) {
      long intIndex = idx.intValue();
      if (intIndex >= Integer.MIN_VALUE && intIndex <= Integer.MAX_VALUE) {
        return list.nativeGetAt((int) intIndex);
      }
    }
    if (celVal instanceof Indexer indexer) {
      return indexer.get(idx);
    }
    if (isUnknown(celVal)) {
      return celVal;
    }
    // TODO: If the types.Err value contains more than just an error message at some point in the
    //  future, then it would be reasonable to return error values as ref.Val types rather than
    //  simple go error types.
    throwErrorAsIllegalStateException(celVal);
    return noSuchOverload(celVal, "ref-resolve", null);
  }
}

/** Attribute factory that can convert a variable to its checked aggregate type. */
interface CheckedAttributeFactory extends AttributeFactory {
  /** Returns an attribute for a variable that {@code materializer} converts before it is used. */
  NamespacedAttribute checkedAttribute(
      long id, String name, CheckedAggregateMaterializer materializer);
}

/** Default {@link AttributeFactory} implementation. */
final class AttrFactory implements CheckedAttributeFactory {
  private final Container container;
  private final TypeAdapter adapter;
  private final TypeProvider provider;

  AttrFactory(Container container, TypeAdapter adapter, TypeProvider provider) {
    this.container = container;
    this.adapter = adapter;
    this.provider = provider;
  }

  /**
   * AbsoluteAttribute refers to a variable value and an optional qualifier path.
   *
   * <p>The namespaceNames represent the names the variable could have based on namespace resolution
   * rules.
   */
  @Override
  public AbsoluteAttribute absoluteAttribute(long id, String... names) {
    return new AbsoluteAttribute(id, names, new ArrayList<>(), adapter, provider, this, null);
  }

  @Override
  public AbsoluteAttribute checkedAttribute(
      long id, String name, CheckedAggregateMaterializer materializer) {
    return new AbsoluteAttribute(
        id, new String[] {name}, new ArrayList<>(), adapter, provider, this, materializer);
  }

  /**
   * ConditionalAttribute supports the case where an attribute selection may occur on a conditional
   * expression, e.g. (cond ? a : b).c
   */
  @Override
  public AttributeFactory.Attribute conditionalAttribute(
      long id, Interpretable expr, AttributeFactory.Attribute t, AttributeFactory.Attribute f) {
    return new ConditionalAttribute(id, expr, t, f, adapter, this);
  }

  /**
   * MaybeAttribute collects variants of unchecked AbsoluteAttribute values which could either be
   * direct variable accesses or some combination of variable access with qualification.
   */
  @Override
  public Attribute maybeAttribute(long id, String name) {
    return maybeAttribute(id, name, container, adapter, provider, this);
  }

  /** Creates a maybe attribute whose attributes come from the given factory. */
  static Attribute maybeAttribute(
      long id,
      String name,
      Container container,
      TypeAdapter adapter,
      TypeProvider provider,
      AttributeFactory factory) {
    List<NamespacedAttribute> attrs = new ArrayList<>();
    // The leading dot must stay, because it also bypasses comprehension variables.
    attrs.add(
        name.startsWith(".")
            ? factory.absoluteAttribute(id, name)
            : factory.absoluteAttribute(id, container.resolveCandidateNames(name)));
    return new MaybeAttribute(id, attrs, adapter, provider, factory);
  }

  /** RelativeAttribute refers to an expression and an optional qualifier path. */
  @Override
  public Attribute relativeAttribute(long id, Interpretable operand) {
    return new RelativeAttribute(id, operand, new ArrayList<>(), adapter, this);
  }

  /** NewQualifier is an implementation of the AttributeFactory interface. */
  @Override
  public AttributeFactory.Qualifier newQualifier(Type objType, long qualID, Object val) {
    // Before creating a new qualifier check to see if this is a protobuf message field access.
    // If so, use the precomputed GetFrom qualification method rather than the standard
    // stringQualifier.
    if (val instanceof String str) {
      if (objType != null && !objType.getMessageType().isEmpty()) {
        FieldType ft = provider.findFieldType(objType.getMessageType(), str);
        if (ft != null && ft.isSet != null && ft.getFrom != null) {
          return new FieldQualifier(qualID, str, ft, adapter);
        }
      }
    }
    return newQualifierStatic(adapter, qualID, val);
  }

  @Override
  public String toString() {
    return "AttrFactory{"
        + "container="
        + container
        + ", adapter="
        + adapter
        + ", provider="
        + provider
        + '}';
  }
}

/**
 * @param namespaceNames namespaceNames represent the names the variable could have based on
 *     declared container (package) of the expression.
 * @param materializer converts the variable to its checked aggregate type before the qualifiers
 *     apply, or {@code null}
 */
record AbsoluteAttribute(
    long id,
    String[] namespaceNames,
    List<Qualifier> qualifiers,
    TypeAdapter adapter,
    TypeProvider provider,
    AttributeFactory fac,
    CheckedAggregateMaterializer materializer)
    implements Qualifier, NamespacedAttribute, Coster {
  AbsoluteAttribute(
      long id,
      String[] namespaceNames,
      List<Qualifier> qualifiers,
      TypeAdapter adapter,
      TypeProvider provider,
      AttributeFactory fac,
      CheckedAggregateMaterializer materializer) {
    this.id = id;
    this.namespaceNames = Objects.requireNonNull(namespaceNames);
    this.qualifiers = Objects.requireNonNull(qualifiers);
    this.adapter = Objects.requireNonNull(adapter);
    this.provider = Objects.requireNonNull(provider);
    this.fac = Objects.requireNonNull(fac);
    this.materializer = materializer;
  }

  /** Returns the same variable with other qualifiers. */
  AbsoluteAttribute withQualifiers(List<Qualifier> newQualifiers) {
    return new AbsoluteAttribute(
        id, namespaceNames, newQualifiers, adapter, provider, fac, materializer);
  }

  /** ID implements the Attribute interface method. */
  @Override
  public long id() {
    return id;
  }

  /** Cost implements the Coster interface method. */
  @Override
  public Cost cost() {
    long min = 0L;
    long max = 0L;
    for (Qualifier q : qualifiers) {
      Cost qc = Cost.estimateCost(q);
      min += qc.min;
      max += qc.max;
    }
    min++; // For object retrieval.
    max++;
    return costOf(min, max);
  }

  /** AddQualifier implements the Attribute interface method. */
  @Override
  public Attribute addQualifier(Qualifier q) {
    qualifiers.add(q);
    return this;
  }

  /** CandidateVariableNames implements the NamespaceAttribute interface method. */
  @Override
  public String[] candidateVariableNames() {
    return namespaceNames;
  }

  /**
   * Qualifiers returns the list of Qualifier instances associated with the namespaced attribute.
   */
  @Override
  public List<Qualifier> qualifiers() {
    return qualifiers;
  }

  /** Qualify is an implementation of the Qualifier interface method. */
  @Override
  public Object qualify(Activation vars, Object obj) {
    Object val = resolve(vars);
    if (isUnknown(val)) {
      return val;
    }
    Qualifier qual = fac.newQualifier(null, id, val);
    return qual.qualify(vars, obj);
  }

  /**
   * Resolve returns the resolved Attribute value given the Activation, or error if the Attribute
   * variable is not found, or if its Qualifiers cannot be applied successfully.
   */
  @Override
  public Object resolve(Activation vars) {
    return tryResolve(vars);
  }

  /**
   * Resolves the first matching namespaced variable or type and applies this attribute's
   * qualifiers.
   *
   * @param vars runtime variables
   * @return the resolved value
   * @throws RuntimeException if no candidate variable or type exists, or a qualifier cannot be
   *     applied
   */
  @Override
  public Object tryResolve(Activation vars) {
    Object local = tryResolveCurrentVar(vars);
    if (local != null) {
      return local;
    }
    for (String nm : namespaceNames) {
      // If the variable is found, process it. Otherwise, wait until the checks to
      // determine whether the type is unknown before returning.
      Object obj = VarActivation.resolveVariable(vars, nm);
      if (Activation.ABSENT != obj) {
        return resolveQualifiers(vars, obj);
      }
      // Attempt to resolve the qualified type name if the name is not a variable identifier.
      Val typ = provider.findIdent(nm.startsWith(".") ? nm.substring(1) : nm);
      if (typ != null) {
        if (qualifiers.isEmpty()) {
          return typ;
        }
        throw noSuchAttributeException(this);
      }
    }
    throw noSuchAttributeException(this);
  }

  Object tryResolveCurrentVar(Activation vars) {
    if (namespaceNames.length > 1 || !qualifiers.isEmpty()) {
      String localName = namespaceNames[namespaceNames.length - 1];
      for (Activation scope = vars; scope instanceof VarActivation var; scope = var.parent) {
        if (localName.equals(var.name)) {
          return resolveQualifiers(vars, var.val);
        }
      }
    }
    return null;
  }

  private Object resolveQualifiers(Activation vars, Object obj) {
    Object op = obj;
    if (materializer != null && !(obj instanceof Val val && isUnknownOrError(val))) {
      op = materializer.materializeOperand(obj);
      if (op instanceof Err) {
        // Like an operand that is not a variable, see RelativeAttribute.
        throw new ErrException("message: %s", op);
      }
    }
    for (int i = 0; i < qualifiers.size(); i++) {
      Qualifier qual = qualifiers.get(i);
      Object op2 = qualify(vars, op, qual, i == qualifiers.size() - 1);
      if (op2 instanceof Err) {
        return op2;
      }
      // Host lists and maps can hold Java null, which is a CEL null value.
      op = op2 != null ? op2 : NullValue;
    }
    return op;
  }

  private Object qualify(Activation vars, Object obj, Qualifier qualifier, boolean last) {
    if (last && qualifier instanceof ValQualifier) {
      return ((ValQualifier) qualifier).qualifyToVal(vars, obj);
    }
    return qualifier.qualify(vars, obj);
  }

  /** String implements the Stringer interface method. */
  @Override
  public String toString() {
    return "id: " + id + ", names: " + Arrays.toString(namespaceNames);
  }
}

record ConditionalAttribute(
    long id,
    Interpretable expr,
    Attribute truthy,
    Attribute falsy,
    TypeAdapter adapter,
    AttributeFactory fac)
    implements Qualifier, Attribute, Coster {

  /** ID is an implementation of the Attribute interface method. */
  @Override
  public long id() {
    return id;
  }

  /**
   * Cost provides the heuristic cost of a ternary operation {@code &lt;expr&gt; ? &lt;t&gt; :
   * &lt;f&gt;}. The cost is computed as {@code cost(expr)} plus the min/max costs of evaluating
   * either `t` or `f`.
   */
  @Override
  public Cost cost() {
    Cost t = Cost.estimateCost(truthy);
    Cost f = Cost.estimateCost(falsy);
    Cost e = Cost.estimateCost(expr);
    return costOf(e.min + Math.min(t.min, f.min), e.max + Math.max(t.max, f.max));
  }

  /**
   * AddQualifier appends the same qualifier to both sides of the conditional, in effect managing
   * the qualification of alternate attributes.
   */
  @Override
  public Attribute addQualifier(Qualifier qual) {
    truthy.addQualifier(qual); // just do
    falsy.addQualifier(qual); // just do
    return this;
  }

  /** Qualify is an implementation of the Qualifier interface method. */
  @Override
  public Object qualify(Activation vars, Object obj) {
    Object val = resolve(vars);
    if (isUnknown(val)) {
      return val;
    }
    Qualifier qual = fac.newQualifier(null, id, val);
    return qual.qualify(vars, obj);
  }

  /** Resolve evaluates the condition, and then resolves the truthy or falsy branch accordingly. */
  @Override
  public Object resolve(Activation vars) {
    Val val = expr.eval(vars);
    if (val == null) {
      throw noSuchAttributeException(this);
    }
    if (isError(val)) {
      throw new ErrException("message: %s", val);
    }
    if (val == True) {
      return truthy.resolve(vars);
    }
    if (val == False) {
      return falsy.resolve(vars);
    }
    if (isUnknown(val)) {
      return val;
    }
    return maybeNoSuchOverloadErr(val);
  }

  /** String is an implementation of the Stringer interface method. */
  @Override
  public String toString() {
    return String.format("id: %d, truthy attribute: %s, falsy attribute: %s", id, truthy, falsy);
  }
}

record MaybeAttribute(
    long id,
    List<NamespacedAttribute> attrs,
    TypeAdapter adapter,
    TypeProvider provider,
    AttributeFactory fac)
    implements Coster, Attribute, Qualifier {

  /** ID is an implementation of the Attribute interface method. */
  @Override
  public long id() {
    return id;
  }

  /**
   * Cost implements the Coster interface method. The min cost is computed as the minimal cost among
   * all the possible attributes, the max cost ditto.
   */
  @Override
  public Cost cost() {
    long min = Long.MAX_VALUE;
    long max = 0L;
    for (NamespacedAttribute a : attrs) {
      Cost ac = Cost.estimateCost(a);
      min = Long.min(min, ac.min);
      max = Long.max(max, ac.max);
    }
    return costOf(min, max);
  }

  /**
   * AddQualifier adds a qualifier to each possible attribute variant, and also creates a new
   * namespaced variable from the qualified value.
   *
   * <p>The algorithm for building the maybe attribute is as follows:
   *
   * <ol>
   *   <li>Create a maybe attribute from a simple identifier when it occurs in a parsed-only
   *       expression <br>
   *       <br>
   *       {@code mb = MaybeAttribute(&lt;id&gt;, "a")} <br>
   *       <br>
   *       Initializing the maybe attribute creates an absolute attribute internally which includes
   *       the possible namespaced names of the attribute. In this example, let's assume we are in
   *       namespace 'ns', then the maybe is either one of the following variable names: <br>
   *       <br>
   *       possible variables names -- ns.a, a
   *   <li>Adding a qualifier to the maybe means that the variable name could be a longer qualified
   *       name, or a field selection on one of the possible variable names produced earlier: <br>
   *       <br>
   *       {@code mb.AddQualifier("b")} <br>
   *       <br>
   *       possible variables names -- ns.a.b, a.b<br>
   *       possible field selection -- ns.a['b'], a['b']
   * </ol>
   *
   * If none of the attributes within the maybe resolves a value, the result is an error.
   */
  @Override
  public Attribute addQualifier(Qualifier qual) {
    String str = "";
    boolean isStr = false;
    if (qual instanceof ConstantQualifier cq) {
      Object cqv = cq.value().value();
      if (cqv instanceof String) {
        str = (String) cqv;
        isStr = true;
      }
    }
    String[] augmentedNames = null;
    // First add the qualifier to all existing attributes in the oneof.
    for (NamespacedAttribute attr : attrs) {
      if (isStr && attr.qualifiers().isEmpty()) {
        String[] candidateVars = attr.candidateVariableNames();
        augmentedNames = new String[candidateVars.length];
        for (int i = 0; i < candidateVars.length; i++) {
          String name = candidateVars[i];
          augmentedNames[i] = String.format("%s.%s", name, str);
        }
      }
      attr.addQualifier(qual);
    }
    // Next, ensure the most specific variable / type reference is searched first. No variable name
    // continues after a qualifier that isn't a string.
    if (augmentedNames != null) {
      attrs.add(0, fac.absoluteAttribute(qual.id(), augmentedNames));
    }
    return this;
  }

  /** Qualify is an implementation of the Qualifier interface method. */
  @Override
  public Object qualify(Activation vars, Object obj) {
    Object val = resolve(vars);
    if (isUnknown(val)) {
      return val;
    }
    Qualifier qual = fac.newQualifier(null, id, val);
    return qual.qualify(vars, obj);
  }

  /**
   * Resolve follows the variable resolution rules to determine whether the attribute is a variable
   * or a field selection.
   */
  @Override
  public Object resolve(Activation vars) {
    for (NamespacedAttribute attr : attrs) {
      AbsoluteAttribute absolute = null;
      if (attr instanceof AbsoluteAttribute absoluteAttribute) {
        absolute = absoluteAttribute;
      } else if (attr instanceof AttributePattern.AttributeMatcher matcher) {
        absolute = matcher.attribute();
      }
      if (absolute != null) {
        Object result = absolute.tryResolveCurrentVar(vars);
        if (result != null) {
          return result;
        }
      }
    }
    for (NamespacedAttribute attr : attrs) {
      try {
        return attr.tryResolve(vars);
      } catch (ErrException ignore) {
      }
    }
    // Else, produce a no such attribute error.
    throw noSuchAttributeException(this);
  }

  /** String is an implementation of the Stringer interface method. */
  @Override
  public String toString() {
    return String.format("id: %s, attributes: %s", id, attrs);
  }
}

record RelativeAttribute(
    long id,
    Interpretable operand,
    List<Qualifier> qualifiers,
    TypeAdapter adapter,
    AttributeFactory fac)
    implements Coster, Qualifier, Attribute {

  /** ID is an implementation of the Attribute interface method. */
  @Override
  public long id() {
    return id;
  }

  /** Cost implements the Coster interface method. */
  @Override
  public Cost cost() {
    Cost c = Cost.estimateCost(operand);
    long min = c.min;
    long max = c.max;
    for (Qualifier qual : qualifiers) {
      Cost q = Cost.estimateCost(qual);
      min += q.min;
      max += q.max;
    }
    return costOf(min, max);
  }

  /** AddQualifier implements the Attribute interface method. */
  @Override
  public Attribute addQualifier(Qualifier qual) {
    qualifiers.add(qual);
    return this;
  }

  /** Qualify is an implementation of the Qualifier interface method. */
  @Override
  public Object qualify(Activation vars, Object obj) {
    Object val = resolve(vars);
    if (isUnknown(val)) {
      return val;
    }
    Qualifier qual = fac.newQualifier(null, id, val);
    return qual.qualify(vars, obj);
  }

  /** Resolve expression value and qualifier relative to the expression result. */
  @Override
  public Object resolve(Activation vars) {
    // First, evaluate the operand.
    Val v = operand.eval(vars);
    if (isError(v)) {
      throw new ErrException("message: %s", v);
    }
    if (isUnknown(v)) {
      return v;
    }
    // Next, qualify it. Qualification handles unkonwns as well, so there's no need to recheck.
    Object obj = v;
    for (int i = 0; i < qualifiers.size(); i++) {
      Qualifier qual = qualifiers.get(i);
      if (i == qualifiers.size() - 1 && qual instanceof ValQualifier) {
        obj = ((ValQualifier) qual).qualifyToVal(vars, obj);
      } else {
        obj = qual.qualify(vars, obj);
      }
      if (obj instanceof Err) {
        return obj;
      }
      // Host objects, lists, and maps can hold Java null, which is a CEL null value.
      if (obj == null) {
        obj = NullValue;
      }
    }
    return obj;
  }

  /** String is an implementation of the Stringer interface method. */
  @Override
  public String toString() {
    return String.format("id: %d, operand: %s", id, operand);
  }
}

record AttrQualifier(long id, Attribute attribute) implements Coster, Attribute {

  /** Cost returns zero for constant field qualifiers */
  @Override
  public Cost cost() {
    return Cost.estimateCost(attribute);
  }

  @Override
  public Attribute addQualifier(Qualifier q) {
    return attribute.addQualifier(q);
  }

  @Override
  public Object resolve(Activation a) {
    return attribute.resolve(a);
  }

  @Override
  public Object qualify(Activation vars, Object obj) {
    return attribute.qualify(vars, obj);
  }

  @Override
  public String toString() {
    return "AttrQualifier{" + "id=" + id + ", attribute=" + attribute + '}';
  }
}

final class StringQualifier implements Coster, ConstantQualifierEquator, QualifierValueEquator {
  final long id;
  final String value;
  final Val celValue;
  final TypeAdapter adapter;

  StringQualifier(long id, String value, Val celValue, TypeAdapter adapter) {
    this.id = id;
    this.value = value;
    this.celValue = celValue;
    this.adapter = adapter;
  }

  /** ID is an implementation of the Qualifier interface method. */
  @Override
  public long id() {
    return id;
  }

  /** Qualify implements the Qualifier interface method. */
  @SuppressWarnings("rawtypes")
  @Override
  public Object qualify(org.projectnessie.cel.interpreter.Activation vars, Object obj) {
    String s = value;
    if (obj instanceof Map m) {
      obj = HostMaps.get(m, s);
      if (obj == HostMaps.ABSENT) {
        obj = HostMaps.get(m, celValue);
        if (obj == HostMaps.ABSENT) {
          return noSuchKey(celValue);
        }
      }
      return obj != null ? obj : NullValue;
    }
    if (isUnknown(obj)) {
      return obj;
    }
    return refResolve(adapter, celValue, obj);
  }

  /** Value implements the ConstantQualifier interface */
  @Override
  public Val value() {
    return celValue;
  }

  /** Cost returns zero for constant field qualifiers */
  @Override
  public Cost cost() {
    return Cost.None;
  }

  @Override
  public boolean qualifierValueEquals(Object value) {
    if (value instanceof String) {
      return this.value.equals(value);
    }
    return false;
  }

  @Override
  public String toString() {
    return "StringQualifier{"
        + "id="
        + id
        + ", value='"
        + value
        + '\''
        + ", celValue="
        + celValue
        + ", adapter="
        + adapter
        + '}';
  }
}

final class DoubleQualifier implements Coster, ConstantQualifierEquator {
  final long id;
  final double value;
  final Val celValue;
  final TypeAdapter adapter;

  DoubleQualifier(long id, double value, Val celValue, TypeAdapter adapter) {
    this.id = id;
    this.value = value;
    this.celValue = celValue;
    this.adapter = adapter;
  }

  /** ID is an implementation of the Qualifier interface method. */
  @Override
  public long id() {
    return id;
  }

  /** Qualify implements the Qualifier interface method. */
  @SuppressWarnings({"rawtypes", "DuplicatedCode"})
  @Override
  public Object qualify(org.projectnessie.cel.interpreter.Activation vars, Object obj) {
    double i = value;
    if (obj instanceof Map m) {
      // Only an integral value in the int range has an equal Java Integer key.
      boolean intKey = i == (int) i;
      obj = HostMaps.get(m, i);
      if (obj == HostMaps.ABSENT && intKey) {
        obj = HostMaps.get(m, (int) i);
      }
      if (obj == HostMaps.ABSENT) {
        obj = HostMaps.get(m, celValue);
        if (obj == HostMaps.ABSENT) {
          // CEL compares numeric keys across types, and the adapter may widen narrow host keys.
          return refResolve(adapter, celValue, m);
        }
      }
      return obj;
    }
    if (obj.getClass().isArray()) {
      int l = Array.getLength(obj);
      if (i != (int) i || i < 0 || i >= l) {
        // A non-integral index is an error, as for the adapted list.
        return refResolve(adapter, celValue, obj);
      }
      obj = Array.get(obj, (int) i);
      return obj;
    }
    if (obj instanceof List list) {
      int l = list.size();
      if (i != (int) i || i < 0 || i >= l) {
        return refResolve(adapter, celValue, obj);
      }
      obj = list.get((int) i);
      return obj;
    }
    if (isUnknown(obj)) {
      return obj;
    }
    return refResolve(adapter, celValue, obj);
  }

  /** Value implements the ConstantQualifier interface */
  @Override
  public Val value() {
    return celValue;
  }

  /** Cost returns zero for constant field qualifiers */
  @Override
  public Cost cost() {
    return Cost.None;
  }

  @Override
  public boolean qualifierValueEquals(Object value) {
    if (value instanceof ULong) {
      return false;
    }
    if (value instanceof Number) {
      return this.value == ((Number) value).doubleValue();
    }
    return false;
  }

  @Override
  public String toString() {
    return "DoubleQualifier{"
        + "id="
        + id
        + ", value="
        + value
        + ", celValue="
        + celValue
        + ", adapter="
        + adapter
        + '}';
  }
}

final class IntQualifier implements Coster, ConstantQualifierEquator {
  final long id;
  final long value;
  final Val celValue;
  final TypeAdapter adapter;

  IntQualifier(long id, long value, Val celValue, TypeAdapter adapter) {
    this.id = id;
    this.value = value;
    this.celValue = celValue;
    this.adapter = adapter;
  }

  /** ID is an implementation of the Qualifier interface method. */
  @Override
  public long id() {
    return id;
  }

  /** Qualify implements the Qualifier interface method. */
  @SuppressWarnings({"rawtypes", "DuplicatedCode"})
  @Override
  public Object qualify(org.projectnessie.cel.interpreter.Activation vars, Object obj) {
    long i = value;
    if (obj instanceof Map m) {
      // Only a value in the int range has an equal Java Integer key.
      boolean intKey = i == (int) i;
      obj = HostMaps.get(m, i);
      if (obj == HostMaps.ABSENT && intKey) {
        obj = HostMaps.get(m, (int) i);
      }
      if (obj == HostMaps.ABSENT) {
        obj = HostMaps.get(m, celValue);
        if (obj == HostMaps.ABSENT) {
          // CEL compares numeric keys across types, and the adapter may widen narrow host keys.
          return HostMaps.hasOnlyKeysOf(m, Long.class, Integer.class)
              ? noSuchKey(celValue)
              : refResolve(adapter, celValue, m);
        }
      }
      return obj;
    }
    if (obj.getClass().isArray()) {
      int l = Array.getLength(obj);
      if (i < 0 || i >= l) {
        throw indexOutOfBoundsException(i);
      }
      obj = Array.get(obj, (int) i);
      return obj;
    }
    if (obj instanceof List list) {
      int l = list.size();
      if (i < 0 || i >= l) {
        throw indexOutOfBoundsException(i);
      }
      obj = list.get((int) i);
      return obj;
    }
    if (isUnknown(obj)) {
      return obj;
    }
    return refResolve(adapter, celValue, obj);
  }

  /** Value implements the ConstantQualifier interface */
  @Override
  public Val value() {
    return celValue;
  }

  /** Cost returns zero for constant field qualifiers */
  @Override
  public Cost cost() {
    return Cost.None;
  }

  @Override
  public boolean qualifierValueEquals(Object value) {
    if (value instanceof ULong) {
      return false;
    }
    if (value instanceof Number) {
      return this.value == ((Number) value).longValue();
    }
    return false;
  }

  @Override
  public String toString() {
    return "IntQualifier{"
        + "id="
        + id
        + ", value="
        + value
        + ", celValue="
        + celValue
        + ", adapter="
        + adapter
        + '}';
  }
}

final class UintQualifier implements Coster, ConstantQualifierEquator {
  final long id;
  final long value;
  final Val celValue;
  final TypeAdapter adapter;

  UintQualifier(long id, long value, Val celValue, TypeAdapter adapter) {
    this.id = id;
    this.value = value;
    this.celValue = celValue;
    this.adapter = adapter;
  }

  /** ID is an implementation of the Qualifier interface method. */
  @Override
  public long id() {
    return id;
  }

  /** Qualify implements the Qualifier interface method. */
  @SuppressWarnings("rawtypes")
  @Override
  public Object qualify(org.projectnessie.cel.interpreter.Activation vars, Object obj) {
    long i = value;
    if (obj instanceof Map m) {
      obj = HostMaps.get(m, ULong.valueOf(i));
      if (obj == HostMaps.ABSENT) {
        obj = HostMaps.get(m, celValue);
        if (obj == HostMaps.ABSENT) {
          // CEL compares numeric keys across types, and the adapter may widen narrow host keys.
          return HostMaps.hasOnlyKeysOf(m, ULong.class, ULong.class)
              ? noSuchKey(celValue)
              : refResolve(adapter, celValue, m);
        }
      }
      return obj;
    }
    if (obj.getClass().isArray()) {
      int l = Array.getLength(obj);
      // An index of 2^63 or more is negative as a signed long.
      if (i < 0 || i >= l) {
        return refResolve(adapter, celValue, obj);
      }
      obj = Array.get(obj, (int) i);
      return obj;
    }
    if (isUnknown(obj)) {
      return obj;
    }
    return refResolve(adapter, celValue, obj);
  }

  /** Value implements the ConstantQualifier interface */
  @Override
  public Val value() {
    return celValue;
  }

  /** Cost returns zero for constant field qualifiers */
  @Override
  public Cost cost() {
    return Cost.None;
  }

  @Override
  public boolean qualifierValueEquals(Object value) {
    if (value instanceof ULong) {
      return this.value == ((ULong) value).longValue();
    }
    return false;
  }

  @Override
  public String toString() {
    return "UintQualifier{"
        + "id="
        + id
        + ", value="
        + value
        + ", celValue="
        + celValue
        + ", adapter="
        + adapter
        + '}';
  }
}

final class BoolQualifier implements Coster, ConstantQualifierEquator {
  final long id;
  final boolean value;
  final Val celValue;
  final TypeAdapter adapter;

  BoolQualifier(long id, boolean value, Val celValue, TypeAdapter adapter) {
    this.id = id;
    this.value = value;
    this.celValue = celValue;
    this.adapter = adapter;
  }

  /** ID is an implementation of the Qualifier interface method. */
  @Override
  public long id() {
    return id;
  }

  /** Qualify implements the Qualifier interface method. */
  @SuppressWarnings("rawtypes")
  @Override
  public Object qualify(org.projectnessie.cel.interpreter.Activation vars, Object obj) {
    boolean b = value;
    if (obj instanceof Map m) {
      obj = HostMaps.get(m, b);
      if (obj == HostMaps.ABSENT) {
        obj = HostMaps.get(m, celValue);
        if (obj == HostMaps.ABSENT) {
          return noSuchKey(celValue);
        }
      }
    } else if (isUnknown(obj)) {
      return obj;
    } else {
      return refResolve(adapter, celValue, obj);
    }
    return obj;
  }

  /** Value implements the ConstantQualifier interface */
  @Override
  public Val value() {
    return celValue;
  }

  /** Cost returns zero for constant field qualifiers */
  @Override
  public Cost cost() {
    return Cost.None;
  }

  @Override
  public boolean qualifierValueEquals(Object value) {
    if (value instanceof Boolean) {
      return this.value == (Boolean) value;
    }
    return false;
  }

  @Override
  public String toString() {
    return "BoolQualifier{"
        + "id="
        + id
        + ", value="
        + value
        + ", celValue="
        + celValue
        + ", adapter="
        + adapter
        + '}';
  }
}

/**
 * Guarded single-key probes of host maps. A restricted map, such as a {@link java.util.TreeMap},
 * throws for a key of another type; that counts as absent, and absent is distinguished from a
 * present {@code null} value.
 */
final class HostMaps {
  /** Returned by {@link #get} when the map has no entry for the key. */
  static final Object ABSENT = new Object();

  private HostMaps() {}

  /**
   * Looks up one key representation in a host map. Constant qualifiers probe the Java key forms
   * first and then the CEL value, for example for {@code Map.of(stringOf("a"), intOf(1))}. A map
   * can mix Java and CEL value keys, so this does not infer the key representation from other
   * entries. Only numeric qualifiers fall back to the adapted map, if it can have an equal key.
   */
  @SuppressWarnings("rawtypes")
  static Object get(Map m, Object key) {
    if (m instanceof IdentityHashMap<?, ?> identityMap) {
      return findEqual(identityMap, key);
    }
    try {
      Object value = m.get(key);
      return value != null || m.containsKey(key) ? value : ABSENT;
    } catch (ClassCastException | NullPointerException e) {
      // A sorted or otherwise restricted map rejects keys it cannot contain.
      return ABSENT;
    }
  }

  /** Finds an equal key in a map that compares its keys by identity, in contrast to CEL. */
  static Object findEqual(IdentityHashMap<?, ?> map, Object key) {
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      if (key.equals(entry.getKey())) {
        return entry.getValue();
      }
    }
    return ABSENT;
  }

  /**
   * Whether all keys have one of two Java types. If both were probed, the adapted map has no equal
   * key either, and copying the whole map to find that out is not necessary.
   */
  static boolean hasOnlyKeysOf(Map<?, ?> m, Class<?> type, Class<?> otherType) {
    for (Object key : m.keySet()) {
      if (!type.isInstance(key) && !otherType.isInstance(key)) {
        return false;
      }
    }
    return true;
  }
}

/**
 * Not actually a qualifier, but conformance-tests require this, although it's actually an error
 * condition.
 */
record NullQualifier(long id, Val celValue, TypeAdapter adapter)
    implements Coster, ConstantQualifierEquator {

  /** ID is an implementation of the Qualifier interface method. */
  @Override
  public long id() {
    return id;
  }

  /**
   * Always an error, because null is neither a map key nor a list index. Returning Java {@code
   * null} would instead mean that the entry exists and holds a CEL null value.
   */
  @Override
  public Object qualify(Activation vars, Object obj) {
    if (isUnknown(obj)) {
      return obj;
    }
    return newErr("invalid qualifier type: %s", celValue.type().typeName());
  }

  /** Value implements the ConstantQualifier interface */
  @Override
  public Val value() {
    return NullValue;
  }

  /** Cost returns zero for constant field qualifiers */
  @Override
  public Cost cost() {
    return Cost.None;
  }

  @Override
  public boolean qualifierValueEquals(Object value) {
    return value == null || value == NullValue;
  }

  @Override
  public String toString() {
    return "NullQualifier{" + "id=" + id + ", celValue=" + celValue + ", adapter=" + adapter + '}';
  }
}

/**
 * fieldQualifier indicates that the qualification is a well-defined field with a known field type.
 * When the field type is known this can be used to improve the speed and efficiency of field
 * resolution.
 */
record FieldQualifier(
    long id,
    String name,
    FieldType fieldType,
    TypeAdapter adapter,
    CheckedAggregateMaterializer aggregateMaterializer)
    implements Coster, ConstantQualifierEquator, ValQualifier {
  FieldQualifier(long id, String name, FieldType fieldType, TypeAdapter adapter) {
    this(id, name, fieldType, adapter, null);
  }

  /** ID is an implementation of the Qualifier interface method. */
  @Override
  public long id() {
    return id;
  }

  /** Qualify implements the Qualifier interface method. */
  @Override
  public Object qualify(Activation vars, Object obj) {
    if (obj instanceof Val value) {
      if (isUnknownOrError(value)) {
        return value;
      }
      obj = value.value();
    }
    return fieldType.getFrom.getFrom(obj);
  }

  @Override
  public Val qualifyToVal(Activation vars, Object obj) {
    Object value = qualify(vars, obj);
    if (value instanceof Val val && isUnknownOrError(val)) {
      return val;
    }
    return aggregateMaterializer != null
        ? aggregateMaterializer.materializeField(value)
        : adapter.nativeToValue(value);
  }

  /** Value implements the ConstantQualifier interface */
  @Override
  public Val value() {
    return stringOf(name);
  }

  /** Cost returns zero for constant field qualifiers */
  @Override
  public Cost cost() {
    return Cost.None;
  }

  @Override
  public boolean qualifierValueEquals(Object value) {
    if (value instanceof String) {
      return this.name.equals(value);
    }
    return false;
  }

  @Override
  public String toString() {
    return "FieldQualifier{"
        + "id="
        + id
        + ", name='"
        + name
        + '\''
        + ", fieldType="
        + fieldType
        + ", adapter="
        + adapter
        + '}';
  }
}

/**
 * Exact aggregate field qualifier that deliberately retains the raw host value for a checked
 * aggregate source node.
 */
final class RawExactAggregateFieldQualifier implements Coster, ConstantQualifierEquator {
  private final FieldQualifier delegate;

  RawExactAggregateFieldQualifier(long id, String name, FieldType fieldType, TypeAdapter adapter) {
    this.delegate = new FieldQualifier(id, name, fieldType, adapter);
  }

  @Override
  public long id() {
    return delegate.id();
  }

  @Override
  public Object qualify(Activation vars, Object obj) {
    return delegate.qualify(vars, obj);
  }

  @Override
  public Val value() {
    return delegate.value();
  }

  @Override
  public Cost cost() {
    return delegate.cost();
  }

  @Override
  public boolean qualifierValueEquals(Object value) {
    return delegate.qualifierValueEquals(value);
  }

  @Override
  public String toString() {
    return "RawExactAggregateFieldQualifier{" + "delegate=" + delegate + '}';
  }
}
