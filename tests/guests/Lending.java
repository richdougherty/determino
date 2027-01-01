import java.util.ArrayDeque;

/** Takes books from a shelf, and gives them back: one too few, or one twice. */
public class Lending {
    static class Book {}

    static class Shelf {
        private final ArrayDeque<Book> books = new ArrayDeque<>();
        private int places;

        synchronized Book borrow(int reader, long since) {
            return books.poll();
        }

        synchronized void giveBack(long at, Book book) {
            books.add(book);
        }

        synchronized boolean trySit() {
            return ++places <= 2;
        }

        synchronized void leave() {
            places--;
        }
    }

    static final Shelf shelf = new Shelf();

    static void forgets() {
        shelf.borrow(1, 5);
    }

    static void returns() {
        Book book = shelf.borrow(2, 6);
        shelf.giveBack(7, book);
    }

    static void returnsTwice() {
        Book book = shelf.borrow(3, 7);
        shelf.giveBack(8, book);
        shelf.giveBack(9, book);
    }

    static void sits() {
        boolean first = shelf.trySit(), second = shelf.trySit(), third = shelf.trySit();
        if (first && second && !third) {
            shelf.leave();
        }
    }

    public static void main(String[] args) throws InterruptedException {
        if (args.length > 0) {
            overloads();
            return;
        }
        shelf.books.add(new Book());
        shelf.books.add(new Book());
        Thread reader = new Thread(Lending::forgets, "reader");
        reader.start();
        reader.join();
        returns();
        returnsTwice();
        // There are two now, and both are the same: the third time there is none.
        returns();
        sits();
    }

    /** Has more than one method of each name, which call each other. */
    static class Counter extends Shelf {
        Book borrow(int reader) {
            return borrow(reader, 0);
        }

        @Override synchronized Book borrow(int reader, long since) {
            return super.borrow(reader, since);
        }

        @Override synchronized void giveBack(long at, Book book) {
            super.giveBack(at, book);
        }

        void giveBack(Book book) {
            giveBack(0, book);
        }
    }

    static void overloads() {
        Counter counter = new Counter();
        counter.giveBack(new Book());
        Book book = counter.borrow(1);
        counter.giveBack(book);
        counter.giveBack(book);
    }
}
