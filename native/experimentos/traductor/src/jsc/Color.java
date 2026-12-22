package jsc;
/** Sustituto de java.awt.Color, que Android no tiene. Lo usan bibliotecas de ajustes (YACL) y varios mods tambien en el servidor. */
public class Color implements java.io.Serializable {
  public static final Color white=new Color(255,255,255), WHITE=white, lightGray=new Color(192,192,192), LIGHT_GRAY=lightGray, gray=new Color(128,128,128), GRAY=gray, darkGray=new Color(64,64,64), DARK_GRAY=darkGray,
    black=new Color(0,0,0), BLACK=black, red=new Color(255,0,0), RED=red, pink=new Color(255,175,175), PINK=pink, orange=new Color(255,200,0), ORANGE=orange, yellow=new Color(255,255,0), YELLOW=yellow,
    green=new Color(0,255,0), GREEN=green, magenta=new Color(255,0,255), MAGENTA=magenta, cyan=new Color(0,255,255), CYAN=cyan, blue=new Color(0,0,255), BLUE=blue;
  private final int v;
  public Color(int r,int g,int b){ this(r,g,b,255); }
  public Color(int r,int g,int b,int a){ if(((r|g|b|a)&~255)!=0) throw new IllegalArgumentException("Color parameter outside of expected range"); v=a<<24|r<<16|g<<8|b; }
  public Color(int rgb){ v=0xff000000|rgb; }
  public Color(int argb,boolean alfa){ v=alfa?argb:0xff000000|argb; }
  public Color(float r,float g,float b){ this(r,g,b,1f); }
  public Color(float r,float g,float b,float a){ this(n(r),n(g),n(b),n(a)); }
  private static int n(float f){ if(!(f>=0f&&f<=1f)) throw new IllegalArgumentException("Color parameter outside of expected range"); return (int)(f*255+0.5f); }
  public int getRGB(){ return v; } public int getRed(){ return v>>16&255; } public int getGreen(){ return v>>8&255; } public int getBlue(){ return v&255; } public int getAlpha(){ return v>>>24; }
  public int getTransparency(){ int a=getAlpha(); return a==255?1:a==0?2:3; }
  public Color brighter(){ int r=getRed(),g=getGreen(),b=getBlue(); if((r|g|b)==0) return new Color(3,3,3,getAlpha()); return new Color(cl(r),cl(g),cl(b),getAlpha()); }
  private static int cl(int c){ if(c>0&&c<3) c=3; return Math.min((int)(c/0.7),255); }
  public Color darker(){ return new Color((int)(getRed()*0.7),(int)(getGreen()*0.7),(int)(getBlue()*0.7),getAlpha()); }
  public float[] getRGBComponents(float[] d){ return getComponents(d); }
  public float[] getRGBColorComponents(float[] d){ return getColorComponents(d); }
  public float[] getComponents(float[] d){ if(d==null) d=new float[4]; getColorComponents(d); d[3]=getAlpha()/255f; return d; }
  public float[] getColorComponents(float[] d){ if(d==null) d=new float[3]; d[0]=getRed()/255f; d[1]=getGreen()/255f; d[2]=getBlue()/255f; return d; }
  public static Color decode(String s){ return new Color(Integer.decode(s)&0xffffff); }
  public static Color getColor(String p){ return getColor(p,null); }
  public static Color getColor(String p,int def){ Integer i=Integer.getInteger(p); return new Color(i==null?def:i); }
  public static Color getColor(String p,Color def){ Integer i=Integer.getInteger(p); return i==null?def:new Color(i); }
  public static Color getHSBColor(float h,float s,float b){ return new Color(HSBtoRGB(h,s,b)); }
  /** Tono, saturacion y brillo (0 a 1) a 0xffRRGGBB. */
  public static int HSBtoRGB(float h,float s,float br){
    float r=br,g=br,b=br;
    if(s!=0){ float t=(h-(float)Math.floor(h))*6f, f=t-(float)Math.floor(t), p=br*(1f-s), q=br*(1f-s*f), u=br*(1f-s*(1f-f));
      switch((int)t){ case 0->{ g=u; b=p; } case 1->{ r=q; b=p; } case 2->{ r=p; b=u; } case 3->{ r=p; g=q; } case 4->{ r=u; g=p; } case 5->{ g=p; b=q; } default->{} } }
    return 0xff000000|(int)(r*255f+0.5f)<<16|(int)(g*255f+0.5f)<<8|(int)(b*255f+0.5f);
  }
  public static float[] RGBtoHSB(int r,int g,int b,float[] d){
    if(d==null) d=new float[3]; int mx=Math.max(r,Math.max(g,b)), mn=Math.min(r,Math.min(g,b)); float s=mx==0?0:(float)(mx-mn)/mx, h=0;
    if(s!=0){ float e=mx-mn, x=(mx-r)/e, y=(mx-g)/e, z=(mx-b)/e; h=(r==mx?z-y:g==mx?2f+x-z:4f+y-x)/6f; if(h<0) h+=1f; }
    d[0]=h; d[1]=s; d[2]=mx/255f; return d;
  }
  public int hashCode(){ return v; }
  public boolean equals(Object o){ return o instanceof Color c&&c.v==v; }
  public String toString(){ return "java.awt.Color[r="+getRed()+",g="+getGreen()+",b="+getBlue()+"]"; }
}
