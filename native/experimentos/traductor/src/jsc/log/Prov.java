package jsc.log;
import org.slf4j.*; import org.slf4j.event.Level; import org.slf4j.helpers.*; import org.slf4j.spi.*; import java.util.concurrent.*;
/** Registro minimo: todo a la salida estandar, sin log4j-core. */
public final class Prov implements SLF4JServiceProvider {
  static final java.io.PrintStream OUT=System.out; static final long T0=System.currentTimeMillis();
  final ConcurrentHashMap<String,Logger> m=new ConcurrentHashMap<>(); final IMarkerFactory mk=new BasicMarkerFactory(); final MDCAdapter md=new NOPMDCAdapter();
  public ILoggerFactory getLoggerFactory(){ return n->m.computeIfAbsent(n,L::new); }
  public IMarkerFactory getMarkerFactory(){ return mk; } public MDCAdapter getMDCAdapter(){ return md; }
  public String getRequestedApiVersion(){ return "2.0.99"; } public void initialize(){}
  static final class L extends LegacyAbstractLogger { L(String n){ name=n; }
    public boolean isTraceEnabled(){return false;} public boolean isDebugEnabled(){return false;} public boolean isInfoEnabled(){return true;} public boolean isWarnEnabled(){return true;} public boolean isErrorEnabled(){return true;}
    protected String getFullyQualifiedCallerName(){ return null; }
    protected void handleNormalizedLoggingCall(Level l,Marker k,String s,Object[] a,Throwable t){ synchronized(OUT){ OUT.printf("[%.1f] [%s/%s]: %s%n",(System.currentTimeMillis()-T0)/1000.0,Thread.currentThread().getName(),l,MessageFormatter.basicArrayFormat(s,a)); if(t!=null){ if(t instanceof net.minecraft.ReportedException r) try{ OUT.println(r.getReport().getDetails()); }catch(Throwable z){ OUT.println("sin detalles "+z); } t.printStackTrace(OUT); } OUT.flush(); } } }
}
