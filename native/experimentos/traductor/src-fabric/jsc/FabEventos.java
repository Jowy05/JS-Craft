package jsc;
import java.util.function.Function;
import net.fabricmc.fabric.api.event.Event; import net.fabricmc.fabric.impl.base.event.*;
/** Los eventos de Fabric sin generar clases al vuelo. Solo para las versiones de Fabric API que las generan (desde Minecraft 26.4). */
@SuppressWarnings({"unchecked","rawtypes"}) public final class FabEventos {
  public static Event createArrayBacked(Class type,Function f){ if(f instanceof CombinedInvokerFactory c&&c.type!=type) throw new IllegalArgumentException("tipo "+c.type+" "+type); ArrayBackedEvent e=new ArrayBackedEvent(type,f); EventFactoryImpl.ARRAY_BACKED_EVENTS.add(e); return e; }
  public static Object newLoop(CombinedInvokerFactory f,Object[] l){ return Bucle.create(f.type,f.method,f.mode.name(),f.passValue,f.threadedParam,f.exceptions.name(),(e,x)->CombinedInvokerFactory.listenerFailed(e,x,f.type.getName()),l); }
  public static void setLoopListeners(CombinedInvokerFactory f,Object loop,Object[] l){ Bucle.setListeners(loop,l); }
  public static int minUnrolled(CombinedInvokerFactory f){ return Integer.MAX_VALUE; }
  public static Object generateUnrolled(CombinedInvokerFactory f,Object[] l){ return null; }
}
