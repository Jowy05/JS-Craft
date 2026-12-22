package jsc.http;
import java.util.*;
public final class HttpHeaders { final Map<String,List<String>> m; HttpHeaders(Map<String,List<String>> m){this.m=m;} public Map<String,List<String>> map(){return m;} public List<String> allValues(String k){return m.getOrDefault(k,List.of());} public Optional<String> firstValue(String k){return allValues(k).stream().findFirst();} public OptionalLong firstValueAsLong(String k){return allValues(k).stream().mapToLong(Long::parseLong).findFirst();} }
