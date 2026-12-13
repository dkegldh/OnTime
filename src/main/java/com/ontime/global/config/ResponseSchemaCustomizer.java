package com.ontime.global.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.core.ResolvableType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;

/**
 * 응답 DTO(record) 스키마에 필수 여부와 null 가능 여부를 표시한다.
 *
 * <p>프론트엔드는 {@code /v3/api-docs} 로 타입을 생성한다. springdoc 기본값은 record 필드를 모두 선택 필드로, null 가능
 * 표시 없이 내보내서 생성된 타입이 실제 응답과 다르다. 응답은 record 의 필드를 빠짐없이 직렬화하므로(null 도 {@code null} 로
 * 나감) 모든 필드를 {@code required} 로 표시하고, null 이 올 수 있는 필드에는 {@code "null"} 타입을 더한다.
 *
 * <ul>
 *   <li>null 가능 여부는 record 구성 요소의 JSpecify {@link Nullable} 로 정한다. 표시가 없으면 null 이 오지 않는다.
 *   <li>대상은 컨트롤러가 2xx 로 돌려주는 record 와, 그 필드로 이어지는 record 다. 요청 DTO 는 Bean Validation 으로
 *       필수 여부가 정해지므로 건드리지 않는다.
 *   <li>스키마 이름과 Java 타입은 operation 단위로 짝을 지어 둔다(이름 규칙을 추측하지 않음). 그 뒤 스키마의 {@code $ref} 와
 *       record 필드 타입을 나란히 따라간다.
 * </ul>
 */
@Component
public class ResponseSchemaCustomizer implements OperationCustomizer, OpenApiCustomizer {

  private static final String SCHEMA_REF_PREFIX = "#/components/schemas/";
  private static final String NULL_TYPE = "null";

  /** 응답 스키마 이름 → 핸들러 반환 타입 (ResponseEntity 를 벗긴 것). */
  private final Map<String, ResolvableType> roots = new ConcurrentHashMap<>();

  @Override
  public Operation customize(Operation operation, HandlerMethod handlerMethod) {
    if (operation.getResponses() == null) {
      return operation;
    }
    ResolvableType body = bodyType(handlerMethod);
    operation
        .getResponses()
        .forEach(
            (code, response) -> {
              if (code.startsWith("2")) {
                refNames(response).forEach(name -> roots.putIfAbsent(name, body));
              }
            });
    return operation;
  }

  private static ResolvableType bodyType(HandlerMethod handlerMethod) {
    ResolvableType type = ResolvableType.forMethodReturnType(handlerMethod.getMethod());
    if (ResponseEntity.class.equals(type.resolve())) {
      return type.getGeneric(0);
    }
    return type;
  }

  private static Set<String> refNames(ApiResponse response) {
    Set<String> names = new LinkedHashSet<>();
    if (response.getContent() == null) {
      return names;
    }
    for (MediaType mediaType : response.getContent().values()) {
      String name = refName(mediaType.getSchema());
      if (name != null) {
        names.add(name);
      }
    }
    return names;
  }

  @Override
  public void customise(OpenAPI openApi) {
    if (openApi.getComponents() == null || openApi.getComponents().getSchemas() == null) {
      return;
    }
    Map<String, Schema> schemas = openApi.getComponents().getSchemas();
    Set<String> visited = new HashSet<>();
    roots.forEach((name, type) -> apply(schemas, name, type, visited));
  }

  private void apply(
      Map<String, Schema> schemas, String name, ResolvableType type, Set<String> visited) {
    Class<?> raw = type.resolve();
    Schema<?> schema = schemas.get(name);
    if (raw == null || !raw.isRecord() || schema == null || !visited.add(name)) {
      return;
    }
    List<String> required = new ArrayList<>();
    forEachComponent(
        schema,
        raw,
        type,
        (component, property, componentType) -> {
          required.add(component.getName());
          if (component.getAnnotatedType().isAnnotationPresent(Nullable.class)) {
            allowNull(name, component.getName(), property);
          }
          String child = childRef(property);
          if (child != null) {
            apply(schemas, child, elementOrSelf(property, componentType), visited);
          }
        });
    schema.setRequired(required);
  }

  @FunctionalInterface
  private interface ComponentVisitor {
    void visit(RecordComponent component, Schema<?> property, ResolvableType componentType);
  }

  private static void forEachComponent(
      Schema<?> schema, Class<?> raw, ResolvableType owner, ComponentVisitor visitor) {
    Map<String, Schema> properties = schema.getProperties();
    if (properties == null) {
      return;
    }
    for (RecordComponent component : raw.getRecordComponents()) {
      Schema<?> property = properties.get(component.getName());
      if (property == null) {
        continue;
      }
      ResolvableType componentType = componentType(raw, owner, component);
      visitor.visit(component, property, componentType);
    }
  }

  /** {@code CursorResponse<T>} 의 {@code List<T>} 처럼 타입 변수가 있으면 바깥 타입의 인자로 푼다. */
  private static ResolvableType componentType(
      Class<?> raw, ResolvableType owner, RecordComponent component) {
    try {
      return ResolvableType.forField(raw.getDeclaredField(component.getName()), owner);
    } catch (NoSuchFieldException e) {
      throw new IllegalStateException("record 필드를 찾을 수 없습니다: " + component, e);
    }
  }

  private static String childRef(Schema<?> property) {
    String direct = refName(property);
    if (direct != null) {
      return direct;
    }
    return property.getItems() == null ? null : refName(property.getItems());
  }

  private static ResolvableType elementOrSelf(Schema<?> property, ResolvableType componentType) {
    if (refName(property) == null && Collection.class.isAssignableFrom(componentType.toClass())) {
      return componentType.asCollection().getGeneric(0);
    }
    return componentType;
  }

  private static String refName(Schema<?> schema) {
    if (schema == null || schema.get$ref() == null) {
      return null;
    }
    String ref = schema.get$ref();
    return ref.startsWith(SCHEMA_REF_PREFIX) ? ref.substring(SCHEMA_REF_PREFIX.length()) : null;
  }

  /**
   * OpenAPI 3.1 방식으로 {@code "null"} 타입을 더한다. 값 목록(enum)이 있으면 null 도 값으로 넣는다(JSON Schema 에서 enum
   * 에 없는 값은 타입이 맞아도 통과하지 못함).
   */
  @SuppressWarnings("unchecked")
  private static void allowNull(String schemaName, String field, Schema<?> property) {
    if (property.get$ref() != null) {
      // 지금은 null 가능한 $ref 필드가 없다. 생기면 anyOf 로 감싸야 하므로 조용히 넘기지 않는다.
      throw new IllegalStateException(
          "null 가능한 $ref 필드는 아직 지원하지 않습니다: " + schemaName + "." + field);
    }
    Set<String> types = new LinkedHashSet<>();
    if (property.getTypes() != null) {
      types.addAll(property.getTypes());
    }
    if (types.isEmpty() && property.getType() != null) {
      types.add(property.getType());
    }
    types.add(NULL_TYPE);
    property.setTypes(types);
    if (property.getEnum() != null && !property.getEnum().contains(null)) {
      ((Schema<Object>) property).addEnumItemObject(null);
    }
  }
}
