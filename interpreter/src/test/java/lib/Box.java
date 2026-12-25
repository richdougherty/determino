package lib; public interface Box { class Cell { volatile Object p; } Cell c(); default void put(Object o){ c().p=o; } default Object take(){ return c().p; } }
