import jakarta.persistence.*;
import java.util.*;
import org.hibernate.*;
import org.hibernate.cfg.Configuration;

/** Entities over H2: saving, a query with a join, a lazy list, an update lost to a version. */
public class HibernateOrm {
    @Entity(name = "Author") public static class Author { @Id @GeneratedValue Long id; String name; @OneToMany(mappedBy = "author", cascade = CascadeType.ALL) List<Book> books = new ArrayList<>(); public Author() { } }
    @Entity(name = "Book") public static class Book { @Id @GeneratedValue Long id; String title; @jakarta.persistence.Version int version; @ManyToOne(fetch = FetchType.LAZY) Author author; public Book() { } Book(String t, Author a) { title = t; author = a; a.books.add(this); } }
    public static void main(String[] a) {
        java.util.logging.LogManager.getLogManager().reset();
        Configuration c = new Configuration().addAnnotatedClass(Author.class).addAnnotatedClass(Book.class)
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:o").setProperty("hibernate.hbm2ddl.auto", "create-drop");
        try (SessionFactory f = c.buildSessionFactory()) {
            f.inTransaction(s -> { Author x = new Author(); x.name = "ann"; new Book("one", x); new Book("two", x); s.persist(x); });
            f.inTransaction(s -> System.out.println(s.createSelectionQuery("select b.title from Book b join b.author x where x.name = :n order by b.title", String.class).setParameter("n", "ann").list()));
            f.inTransaction(s -> { Author x = s.createSelectionQuery("from Author", Author.class).getSingleResult(); System.out.println(Hibernate.isInitialized(x.books) + " " + x.books.size()); });
            Book old = f.fromTransaction(s -> s.createSelectionQuery("from Book where title = 'one'", Book.class).getSingleResult());
            f.inTransaction(s -> s.createSelectionQuery("from Book where title = 'one'", Book.class).getSingleResult().title = "won");
            old.title = "lost";
            try { f.inTransaction(s -> s.merge(old)); System.out.println("?"); } catch (OptimisticLockException e) { System.out.println("OptimisticLockException"); }
        }
    }
}
