import graphql.*;
import graphql.schema.idl.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

public class GraphQl {
    public static void main(String[] a) {
        var types = new SchemaParser().parse("type Query { book(id: ID!): Book books: [Book!]! } type Book { id: ID! title: String by: Author } type Author { name: String! }");
        Map<String, Object> one = Map.of("id", "1", "title", "One"), two = Map.of("id", "2", "title", "Two");
        var w = RuntimeWiring.newRuntimeWiring().type("Query", q -> q.dataFetcher("book", e -> e.getArgument("id").equals("1") ? one : two).dataFetcher("books", e -> CompletableFuture.supplyAsync(() -> List.of(one, two))))
                .type("Book", b -> b.dataFetcher("by", e -> CompletableFuture.supplyAsync(() -> Map.of("name", "by " + ((Map<?, ?>) e.getSource()).get("id"))))).build();
        GraphQL g = GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(types, w)).build();
        System.out.println(g.execute("{ books { title by { name } } }").<Object>getData());
        System.out.println(g.execute(ExecutionInput.newExecutionInput("query($i: ID!) { b: book(id: $i) { ...f } } fragment f on Book { id }").variables(Map.of("i", "2"))).toSpecification());
        System.out.println(g.execute("{ books { nothing } }").getErrors().get(0).getMessage());
    }
}
