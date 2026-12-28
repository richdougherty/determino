"""The stub of the native module names what the module has. Nothing else compares the two."""
import ast
import inspect
import unittest

from support import LIBRARY

from determino import _determino

STUB = LIBRARY / "determino" / "_determino.pyi"


def public(names):
    return {name for name in names if not name.startswith("_")}


class Stub(unittest.TestCase):
    def setUp(self):
        self.stub = ast.parse(STUB.read_text(encoding="utf-8")).body

    def test_it_has_the_modules_names(self):
        named = {n.name for n in self.stub if isinstance(n, (ast.ClassDef, ast.FunctionDef))}
        named |= {n.target.id for n in self.stub if isinstance(n, ast.AnnAssign)}
        self.assertEqual(named, public(dir(_determino)))

    def test_it_has_the_methods_of_each_class_and_their_parameters(self):
        for stub in (n for n in self.stub if isinstance(n, ast.ClassDef)):
            native = getattr(_determino, stub.name)
            methods = {n.name: n for n in stub.body if isinstance(n, ast.FunctionDef)}
            attributes = {n.target.id for n in stub.body if isinstance(n, ast.AnnAssign)}
            self.assertEqual(public(methods) | attributes, public(dir(native)), stub.name)
            for name in public(methods):
                member = getattr(native, name)
                if callable(member):
                    a = methods[name].args
                    given = [p.arg for p in a.posonlyargs + a.args if p.arg != "self"]
                    expected = [p for p in inspect.signature(member).parameters if p != "self"]
                    self.assertEqual(given, expected, f"{stub.name}.{name}")


if __name__ == "__main__":
    unittest.main()
