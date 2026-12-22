package jsc.diez;
public class NamedParameterSpec implements java.security.spec.AlgorithmParameterSpec { public static final NamedParameterSpec X25519=new NamedParameterSpec("X25519"), X448=new NamedParameterSpec("X448"), ED25519=new NamedParameterSpec("Ed25519"); final String n; public NamedParameterSpec(String n){ this.n=n; } public String getName(){ return n; } }
