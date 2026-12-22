package jsc;
import java.net.*; import java.nio.file.*; import java.util.*; import java.util.function.Function; import java.util.jar.*;
 import prebake.runtime.RuntimeClassPath;
/** Lo que Fabric hace generando clases al vuelo o mirando de que jar sale una clase, a la manera de Android. */
@SuppressWarnings({"unchecked","rawtypes"}) public final class Fab {
  public static void prepara(){ J.LOCALIZA=RuntimeClassPath::locateClass; }
  public static Throwable gatherExceptions(Throwable e,Throwable prev,Function<Throwable,Throwable> f){ Throwable t=f.apply(e); Throwable c=e; while(c.getCause()!=null&&c.getCause()!=c) c=c.getCause(); Main.O.println("FALLA MOD "+(t==null?"":String.valueOf(t.getMessage()).replaceAll("(?s).*provided by '([^']+)' at '([^']+)'.*","$1 ($2)"))+" | "+c); e.printStackTrace(Main.O); Main.O.flush(); return Boolean.getBoolean("jsc.estricto")?t:prev; }
  public static java.lang.invoke.MethodHandle findLoadedClassHandle(){ return null; }
  public static Path getCodeSource(Class<?> c){ return RuntimeClassPath.locateClass(c); }
  public static Path getCodeSource(URL u,String p){ Path r=RuntimeClassPath.locate(p); if(r!=null) return r; String s=u.getPath(); int i=s.indexOf("!/"); if(i>0) return Path.of(URI.create(s.substring(0,i))); return Path.of(s.substring(0,s.length()-p.length())); }
  public static Manifest readManifest(Class<?> c) throws java.io.IOException { Path p=RuntimeClassPath.locateClass(c); if(p==null) return null; try(JarFile j=new JarFile(p.toFile())){ return j.getManifest(); } }
}
