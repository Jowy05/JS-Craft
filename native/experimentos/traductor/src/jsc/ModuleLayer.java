package jsc;
import java.util.*;
public class ModuleLayer { public static ModuleLayer boot(){ return new ModuleLayer(); } public Optional<Module> findModule(String n){ return Optional.empty(); } public Set<Module> modules(){ return Set.of(); } }
