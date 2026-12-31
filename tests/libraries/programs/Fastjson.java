import com.alibaba.fastjson2.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/** JSON with readers and writers made as classes. */
public class Fastjson {
    public static class P { private String name; private BigDecimal sum; private LocalDate day; private List<Integer> l;
        public String getName() { return name; } public void setName(String s) { name = s; } public BigDecimal getSum() { return sum; } public void setSum(BigDecimal s) { sum = s; }
        public LocalDate getDay() { return day; } public void setDay(LocalDate d) { day = d; } public List<Integer> getL() { return l; } public void setL(List<Integer> x) { l = x; } }
    public static void main(String[] a) {
        P p = JSON.parseObject("{\"name\":\"ann \\u00fc\",\"sum\":1.20,\"day\":\"2024-02-29\",\"l\":[3,1]}", P.class);
        System.out.println(p.name + " " + p.sum + " " + p.day.plusYears(1) + " " + p.l);
        System.out.println(JSON.toJSONString(p));
        System.out.println(JSON.parseObject("{\"a\":{\"b\":[1,{\"c\":true}]}}").getJSONObject("a").getJSONArray("b").getJSONObject(1).getBoolean("c"));
        System.out.println(JSONPath.eval("{\"a\":[1,2,3]}", "$.a[1]"));
        try { JSON.parse("{\"a\":"); } catch (JSONException e) { System.out.println("JSONException"); }
    }
}
