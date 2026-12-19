package com.ontime.place.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/** Nominatim {@code /search?format=jsonv2&addressdetails=1} 응답의 항목 하나. 쓰는 필드만 읽는다. */
@JsonIgnoreProperties(ignoreUnknown = true)
record NominatimPlace(
    String name,
    @JsonProperty("display_name") String displayName,
    String lat,
    String lon,
    Map<String, String> address) {}
