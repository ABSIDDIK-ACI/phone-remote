package com.phoneremote.app;
import java.net.*; import java.util.*; import org.json.*;
/** Types numbered lines with and without the red dot, to see whether any letters go missing. */
public class Typing { public static void main(String[] a) throws Exception { E2E.port = Integer.parseInt(a[0]); Proto p = E2E.open(0, new byte[16], Proto.pairKey(a[1].replace("-", ""))); p.send("{\"t\":\"pair\",\"s\":\"T\"}"); JSONObject j = E2E.until(p, "paired");
 Proto c = E2E.open(1, Proto.unhex(j.getString("id")), Base64.getDecoder().decode(j.getString("key"))); c.send("{\"t\":\"cl\",\"b\":\"l\"}"); Thread.sleep(600);
 for (int i = 0; i < 8; i++) c.send("{\"t\":\"tx\",\"s\":\"plain" + i + " abcdefghijklmnopqrstuvwxyz\\n\"}"); Thread.sleep(500);
 for (int i = 0; i < 8; i++) { c.send("{\"t\":\"laser\",\"ok\":" + (i % 2 == 0) + "}"); c.send("{\"t\":\"tx\",\"s\":\"dot" + i + " abcdefghijklmnopqrstuvwxyz\\n\"}"); Thread.sleep(i < 4 ? 0 : 300); } c.send("{\"t\":\"ping\"}"); E2E.until(c, "pong"); Thread.sleep(800); System.exit(0); } }
