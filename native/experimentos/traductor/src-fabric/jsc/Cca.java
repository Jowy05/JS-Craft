package jsc;
import java.lang.reflect.*; import java.util.*;
import net.minecraft.resources.Identifier;
import org.ladysnake.cca.api.v3.component.*; import org.ladysnake.cca.api.v3.component.load.*; import org.ladysnake.cca.api.v3.component.tick.*; import org.ladysnake.cca.api.v8.component.CardinalComponent;
import org.ladysnake.cca.internal.base.*; import org.ladysnake.cca.internal.base.asm.CcaBootstrap;
/** Cardinal Components fabrica una clase por cada tipo de contenedor y por cada clave. Android no deja: aqui se hace lo mismo con clases normales. */
@SuppressWarnings({"unchecked","rawtypes"}) public final class Cca {
  public static final class Clave extends ComponentKey { public Clave(Identifier i,Class c){ super(i,c); } public CardinalComponent getInternal(ComponentContainer c){ return ((Contenedor)c).dame(this); } }
  public static final class Contenedor extends AbstractComponentContainer {
    final ComponentKey[] k; final CardinalComponent[] v; final Set<ComponentKey<?>> claves;
    Contenedor(ComponentKey[] k,Set<ComponentKey<?>> claves){ this.k=k; this.claves=claves; v=new CardinalComponent[k.length]; }
    CardinalComponent dame(ComponentKey q){ for(int i=0;i<k.length;i++) if(k[i]==q) return v[i]; return null; }
    public Set<ComponentKey<?>> keys(){ return claves; } public boolean hasComponents(){ return k.length>0; }
    public void tickServerComponents(){ for(CardinalComponent c:v) if(c instanceof ServerTickingComponent s) s.serverTick(); }
    public void tickClientComponents(){ for(CardinalComponent c:v) if(c instanceof ClientTickingComponent s) s.clientTick(); }
    public void onServerLoad(){ for(CardinalComponent c:v) if(c instanceof ServerLoadAwareComponent s) s.loadServerside(); }
    public void onServerUnload(){ for(CardinalComponent c:v) if(c instanceof ServerUnloadAwareComponent s) s.unloadServerside(); }
    public void onClientLoad(){ for(CardinalComponent c:v) if(c instanceof ClientLoadAwareComponent s) s.loadClientside(); }
    public void onClientUnload(){ for(CardinalComponent c:v) if(c instanceof ClientUnloadAwareComponent s) s.unloadClientside(); }
  }
  static Method sam(Class c){ for(Method m:c.getMethods()) if(Modifier.isAbstract(m.getModifiers())&&!m.isDefault()){ m.setAccessible(true); return m; } throw new IllegalArgumentException(""+c); }
  static RuntimeException lanza(Throwable e){ if(e instanceof InvocationTargetException) e=e.getCause(); if(e instanceof RuntimeException r) return r; if(e instanceof Error r) throw r; return new RuntimeException(e); }
  public static Object build(GenericContainerBuilder b){
    if(b.built) throw new IllegalStateException("Cannot build more than one container factory with the same builder"); b.built=true; if(b.factories.isEmpty()) return b.emptyFactory;
    CcaBootstrap.INSTANCE.ensureInitialized(); QualifiedComponentFactory.checkDependenciesSatisfied(b.factories); Map<ComponentKey<?>,QualifiedComponentFactory<Object>> f=QualifiedComponentFactory.sort(b.factories);
    ComponentKey[] k=f.keySet().toArray(new ComponentKey[0]); Object[] fa=new Object[k.length]; for(int i=0;i<k.length;i++) fa[i]=f.get(k[i]).factory(); Set<ComponentKey<?>> cl=Collections.unmodifiableSet(new LinkedHashSet<>((Collection)Arrays.asList(k)));
    if(b.componentFactoryClass==ComponentFactory.class&&b.containerFactoryType==ComponentContainer.Factory.class) return (ComponentContainer.Factory)t->{ Contenedor c=new Contenedor(k,cl); for(int i=0;i<k.length;i++) c.v[i]=Objects.requireNonNull(((ComponentFactory)fa[i]).createComponent(t),"Component factory returned null"); return c; };
    Method s=sam(b.componentFactoryClass); Class t=b.containerFactoryType;
    return Proxy.newProxyInstance(t.getClassLoader(),new Class[]{t},(p,m,a)->{ if(m.getDeclaringClass()==Object.class) return switch(m.getName()){ case "equals"->p==a[0]; case "hashCode"->System.identityHashCode(p); default->"contenedor "+t.getName(); };
      Contenedor c=new Contenedor(k,cl); try { for(int i=0;i<k.length;i++) c.v[i]=Objects.requireNonNull((CardinalComponent)s.invoke(fa[i],a),"Component factory returned null"); } catch(Throwable e){ throw lanza(e); } return c; });
  }
  public static Map spinStaticComponentKeys(CcaBootstrap b,Set ids){ Map m=new HashMap(); for(Object i:ids) m.put(i,Clave.class); return m; }
  public static void spinStaticContainerItf(CcaBootstrap b,Set ids){}
  public static ComponentContainer createEmptyContainer(){ return new Contenedor(new ComponentKey[0],Collections.emptySet()); }
}
