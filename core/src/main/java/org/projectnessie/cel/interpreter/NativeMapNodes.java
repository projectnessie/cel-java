/*
 * Copyright (C) 2026 The Authors of CEL-Java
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

import static org.projectnessie.cel.common.types.Err.newErr;
import static org.projectnessie.cel.interpreter.ValueSignal.signal;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.SortedMap;
import org.projectnessie.cel.common.ULong;
import org.projectnessie.cel.common.types.ref.Val;

/** Key lookups in host maps that are read with their checked type. */
final class NativeMapSources {
  static final Object ABSENT = HostMaps.ABSENT;
  private static final Object INCOMPATIBLE_PROBE = new Object();

  private NativeMapSources() {}

  static Object exactLookup(Map<?, ?> map, Object hostKey, Val celKey) {
    return switch (celKey.type().typeEnum()) {
      case Int -> exactIntLookup(map, celKey.intValue());
      case Uint -> exactUintLookup(map, celKey.intValue());
      default -> exactSingleLookup(map, hostKey);
    };
  }

  static Object exactIntLookup(Map<?, ?> map, long key) {
    boolean inferDuplicates = !(map instanceof SortedMap<?, ?>);
    Object found = ABSENT;
    Object candidate = exactIntProbe(map, key);
    if (candidate != INCOMPATIBLE_PROBE) {
      found = candidate;
    }
    if (key >= Integer.MIN_VALUE && key <= Integer.MAX_VALUE) {
      candidate = exactIntProbe(map, (int) key);
      if (candidate != ABSENT && candidate != INCOMPATIBLE_PROBE) {
        if (found != ABSENT && inferDuplicates) {
          throw signal(newErr("Failed with repeated key"));
        }
        if (found == ABSENT) {
          found = candidate;
        }
      }
    }
    if (key >= Short.MIN_VALUE && key <= Short.MAX_VALUE) {
      candidate = exactIntProbe(map, (short) key);
      if (candidate != ABSENT && candidate != INCOMPATIBLE_PROBE) {
        if (found != ABSENT && inferDuplicates) {
          throw signal(newErr("Failed with repeated key"));
        }
        if (found == ABSENT) {
          found = candidate;
        }
      }
    }
    if (key >= Byte.MIN_VALUE && key <= Byte.MAX_VALUE) {
      candidate = exactIntProbe(map, (byte) key);
      if (candidate != ABSENT && candidate != INCOMPATIBLE_PROBE) {
        if (found != ABSENT && inferDuplicates) {
          throw signal(newErr("Failed with repeated key"));
        }
        if (found == ABSENT) {
          found = candidate;
        }
      }
    }
    // A sorted map may use a comparator that makes several wrapper probes aliases for one entry.
    // It therefore cannot support bounded duplicate inference without an O(n) entry scan.
    return found;
  }

  static Object exactSingleLookup(Map<?, ?> map, Object hostKey) {
    if (map instanceof IdentityHashMap<?, ?> identityMap) {
      return HostMaps.findEqual(identityMap, hostKey);
    }
    Object value = map.get(hostKey);
    return value != null || map.containsKey(hostKey) ? value : ABSENT;
  }

  static Object exactUintLookup(Map<?, ?> map, long key) {
    boolean inferDuplicates = !(map instanceof SortedMap<?, ?>);
    Object found = ABSENT;
    Object candidate = exactIntProbe(map, key);
    if (candidate != INCOMPATIBLE_PROBE) {
      found = candidate;
    }
    candidate = exactIntProbe(map, ULong.valueOf(key));
    if (candidate != ABSENT && candidate != INCOMPATIBLE_PROBE) {
      if (found != ABSENT && inferDuplicates) {
        throw signal(newErr("Failed with repeated key"));
      }
      if (found == ABSENT) {
        found = candidate;
      }
    }
    // A sorted map may use a comparator that makes both uint probes aliases for one entry.
    return found;
  }

  private static Object exactIntProbe(Map<?, ?> map, Object hostKey) {
    try {
      return exactSingleLookup(map, hostKey);
    } catch (ClassCastException incompatibleProbe) {
      return INCOMPATIBLE_PROBE;
    }
  }
}
