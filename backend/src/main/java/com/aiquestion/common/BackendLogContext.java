package com.aiquestion.common;

/** Request-local log attribution. Only verified server identities may bind an owner. */
public final class BackendLogContext {
 private record State(Long owner, boolean suppressed, String trace) {}
 private static final ThreadLocal<State> CURRENT=new ThreadLocal<>();
 private BackendLogContext() {}
 public static void begin(String path) { CURRENT.set(new State(null,path.contains("/management/maintenance/logs"),null)); }
 public static void bind(long owner) { var state=CURRENT.get();if(state!=null && owner>0) CURRENT.set(new State(owner,state.suppressed,TraceContext.get())); }
 public static Long owner() { var state=CURRENT.get();return state==null || state.suppressed ? null : state.owner; }
 public static void trace(String trace) { var state=CURRENT.get();if(state!=null) CURRENT.set(new State(state.owner,state.suppressed,trace)); }
 public static String trace() { var state=CURRENT.get();return state==null?null:state.trace; }
 public static void clear() { CURRENT.remove(); }
}
