"""What systems do now and then: other processors, names with several addresses, damaged datagrams; and what of the JDK
speaks with other JVMs or keeps something."""

import os
import pathlib
import unittest

from support import CLASSES

import determino

LINUX = 'OS_NAME="Linux"' in pathlib.Path(os.environ.get("JAVA_HOME", "/"), "release").read_text()


class Surprises(unittest.TestCase):
    def java(self, world, *arguments, **settings):
        return world.java(CLASSES, "Surprised", arguments=arguments, **settings)

    def test_a_machine_gets_other_processors(self):
        world = determino.World()
        jvm = self.java(world, "processors", processors=8)
        jvm.main.until("Surprised.between")
        jvm.set_processors(2)
        world.run()
        self.assertEqual(jvm.console.split(), ["8", "2"])
        with self.assertRaises(ValueError):
            jvm.set_processors(0)

    def test_a_name_has_several_addresses(self):
        world = determino.World()
        db = self.java(world, "listens", name="db")
        client = self.java(world, "name", name="client")
        world.set_addresses("db.example", ["10.0.0.99", db])
        world.run()
        self.assertEqual(client.console.splitlines(),
                         ["db.example/10.0.0.99 doesn't answer", f"db.example/{db.address} answers"])

    def test_a_name_becomes_unknown(self):
        world = determino.World()
        db = self.java(world, "listens", name="db")
        client = self.java(world, "sends", "db", name="client")
        world.set_addresses("DB", [])
        with self.assertRaises(ValueError):
            world.set_addresses("db", ["ten"])
        world.run(until={client.main: "java.net.UnknownHostException.<init>"})
        self.assertNotEqual(db.address, client.address)

    @unittest.skipUnless(LINUX, "known of Linux alone")
    def test_a_damaged_datagram_is_ready_and_isnt_there(self):
        world = determino.World()
        there = self.java(world, "receives", name="there")
        there.main.until("sun.nio.ch.EPoll.wait")
        here = self.java(world, "sends", "there", name="here")
        here.main.until("Surprised.between")
        first = next(s for s in world.possible_steps() if s.startswith("deliver"))
        world.step(first.replace("deliver", "damage"))
        there.main.until("java.io.PrintStream.println")
        world.run()
        self.assertEqual(there.console.splitlines(), ["1 ready: nothing", "1 ready: 100 bytes"])


class Libraries(unittest.TestCase):
    def test_a_remote_object_is_called(self):
        world = determino.World()
        server = world.java(CLASSES, "Remotes", name="server", arguments=["server"])
        server.main.until(determino.text("write fd 1"))
        client = world.java(CLASSES, "Remotes", name="client", arguments=["client", "server"])
        world.run()
        self.assertEqual([line for line in client.console.splitlines() if line != "not yet"], ["2 5", "on the server"])

    def test_a_bean_is_managed_over_the_network(self):
        world = determino.World()
        jvm = world.java(CLASSES, "Managed")
        world.run()
        self.assertEqual(jvm.console.split(), ["3", "12", "stopped"])

    @unittest.skipUnless(LINUX, "they keep them in stores of their own")
    def test_preferences_are_kept(self):
        world = determino.World()
        jvm = world.java(CLASSES, "Prefers")
        world.run()
        self.assertEqual(jvm.console, "-1\nopen,plates of /shop/kitchen\n")
        again = jvm.java("Prefers", arguments=["removes"])
        world.run()
        self.assertEqual(again.output, "12\nfalse\n")


if __name__ == "__main__":
    unittest.main()
