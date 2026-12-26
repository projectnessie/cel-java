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
package org.projectnessie.cel.common.types.ref;

/**
 * Reads a field from a host object.
 *
 * <p>A getter is associated with a field through {@link FieldType}. The supplied target is an
 * instance accepted by the owning {@link TypeProvider}; the returned Java value is subsequently
 * adapted through the environment's {@link TypeAdapter}. A getter may return Java {@code null} for
 * a present CEL null value. Implementations must be safe for every concurrent use supported by the
 * provider and must not mutate the target.
 */
@FunctionalInterface
public interface FieldGetter {
  /**
   * Reads the field value from {@code target}.
   *
   * @param target host object containing the field
   * @return the field's host representation, possibly {@code null}
   */
  Object getFrom(Object target);
}
