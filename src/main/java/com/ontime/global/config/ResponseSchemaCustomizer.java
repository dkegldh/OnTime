package com.ontime.global.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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
 *   <li>지원하지 않는 모양은 조용히 넘기지 않고 명세 생성을 실패시킨다: 한 스키마 이름이 여러 타입을 가리킴, 요청 본문에서
 *       닿는 스키마(본문, 배열 항목, 그 안의 필드)를 응답에도 씀, 항목 타입을 알 수 없는 배열 응답, null 가능한 {@code $ref}
 *       필드.
 *   <li>{@code GroupedOpenApi} 를 쓰지 않는 전제다. 그룹을 나누면 그룹 명세에는 이 두 customizer 가 적용되지 않으므로
 *       {@code GlobalOperationCustomizer}·{@code GlobalOpenApiCustomizer} 로 바꾸고, 그룹마다 이름이 겹칠 수 있으니
 *       {@code roots} 도 그룹별로 나눠야 한다.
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
              if (code.startsWith("2") && response.getContent() != null) {
                for (MediaType mediaType : response.getContent().values()) {
                  register(mediaType.getSchema(), body);
                }
              }
            });
    return operation;
  }

  /** 본문이 {@code $ref} 면 그 타입, {@code List<X>} 처럼 배열이면 항목의 {@code $ref} 와 X 를 짝짓는다. */
  private void register(Schema<?> schema, ResolvableType body) {
    String name = refName(schema);
    ResolvableType type = body;
    if (name == null && schema != null && schema.getItems() != null) {
      name = refName(schema.getItems());
      type = body.asCollection().getGeneric(0);
      if (name != null && type.resolve() == null) {
        // X[] 이거나 명세만 배열로 선언한 경우. 항목 타입을 모르면 표시할 수 없다.
        throw new IllegalStateException(
            "배열 응답 " + name + " 의 항목 타입을 알 수 없습니다(Collection 이 아님): " + body);
      }
    }
    if (name == null) {
      return;
    }
    ResolvableType existing = roots.putIfAbsent(name, type);
    if (existing != null && !existing.getType().equals(type.getType())) {
      // 같은 스키마 이름에 다른 타입(다른 패키지의 같은 이름 등)이면 엉뚱한 record 로 표시하게 되므로 막는다.
      throw new IllegalStateException(
          "응답 스키마 " + name + " 가 서로 다른 타입을 가리킵니다: " + existing + ", " + type);
    }
  }

  private static ResolvableType bodyType(HandlerMethod handlerMethod) {
    ResolvableType type = ResolvableType.forMethodReturnType(handlerMethod.getMethod());
    if (ResponseEntity.class.equals(type.resolve())) {
      return type.getGeneric(0);
    }
    return type;
  }

  @Override
  public void customise(OpenAPI openApi) {
    if (openApi.getComponents() == null || openApi.getComponents().getSchemas() == null) {
      return;
    }
    Map<String, Schema> schemas = openApi.getComponents().getSchemas();
    Set<String> visited = new HashSet<>();
    roots.forEach((name, type) -> apply(schemas, name, type, visited));
    Set<String> shared = new TreeSet<>(visited);
    shared.retainAll(requestSchemaNames(openApi));
    if (!shared.isEmpty()) {
      // 요청 본문에도 쓰는 record 를 모두 required 로 바꾸면 선택 입력이 필수로 보인다. 요청과 응답 DTO 를 나눠 쓴다.
      throw new IllegalStateException("요청과 응답에 같은 스키마를 쓰고 있습니다: " + shared);
    }
  }

  /** 요청 본문에서 닿는 스키마 전부: 본문의 {@code $ref}, 배열 항목, 그 안의 필드로 이어지는 스키마. */
  private static Set<String> requestSchemaNames(OpenAPI openApi) {
    Set<String> names = new HashSet<>();
    if (openApi.getPaths() == null) {
      return names;
    }
    Map<String, Schema> schemas = openApi.getComponents().getSchemas();
    openApi.getPaths().values().stream()
        .flatMap(pathItem -> pathItem.readOperations().stream())
        .filter(operation -> operation.getRequestBody() != null)
        .filter(operation -> operation.getRequestBody().getContent() != null)
        .flatMap(operation -> operation.getRequestBody().getContent().values().stream())
        .forEach(mediaType -> collectRefs(mediaType.getSchema(), schemas, names));
    return names;
  }

  private static void collectRefs(
      Schema<?> schema, Map<String, Schema> schemas, Set<String> names) {
    if (schema == null) {
      return;
    }
    String name = refName(schema);
    if (name != null) {
      if (names.add(name)) {
        collectRefs(schemas.get(name), schemas, names);
      }
      return;
    }
    collectRefs(schema.getItems(), schemas, names);
    if (schema.getProperties() != null) {
      schema.getProperties().values().forEach(property -> collectRefs(property, schemas, names));
    }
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
