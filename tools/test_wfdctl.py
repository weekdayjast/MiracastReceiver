"""Linux host regression tests: python3 tools/test_wfdctl.py (also works in WSL)."""
import pathlib
import socket
import subprocess
import tempfile
import threading
import unittest


class WfdControlTest(unittest.TestCase):
    HEX = "000600111c440032"

    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix="wfdctl-test-")
        cls.binary = str(pathlib.Path(cls.temp.name) / "wfdctl")
        source = pathlib.Path(__file__).resolve().parents[1] / "MiracastReceiver/app/src/main/cpp/wfdctl.c"
        subprocess.run(["cc", "-Wall", "-Wextra", str(source), "-o", cls.binary], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def exchange(self, replies):
        path = str(pathlib.Path(self.temp.name) / "p2p-dev-wlan0")
        commands = []
        with socket.socket(socket.AF_UNIX, socket.SOCK_DGRAM) as server:
            server.bind(path)
            server.settimeout(10)
            failures = []

            def respond():
                try:
                    for reply in replies:
                        command, address = server.recvfrom(4096)
                        commands.append(command.decode())
                        if reply is not None:
                            server.sendto(reply.encode(), address)
                except Exception as error:
                    failures.append(error)

            worker = threading.Thread(target=respond)
            worker.start()
            try:
                result = subprocess.run([self.binary, path, "ENSURE_SINK " + self.HEX],
                                        capture_output=True, text=True, timeout=15)
                worker.join(11)
                self.assertFalse(worker.is_alive())
                self.assertEqual([], failures)
                return result, commands
            finally:
                pathlib.Path(path).unlink(missing_ok=True)

    def test_existing_correct_ie_is_preserved(self):
        result, commands = self.exchange([self.HEX + "\n"])
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["WFD_SUBELEM_GET 0"], commands)

    def test_empty_ie_is_injected_and_verified(self):
        result, commands = self.exchange(["\n", "OK\n", self.HEX + "\n"])
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["WFD_SUBELEM_GET 0", "WFD_SUBELEM_SET 0 " + self.HEX,
                          "WFD_SUBELEM_GET 0"], commands)

    def test_source_ie_is_replaced_with_sink(self):
        result, _ = self.exchange(["000600101c440032\n", "OK\n", self.HEX + "\n"])
        self.assertEqual(0, result.returncode, result.stderr)

    def test_rejected_set_is_a_failure(self):
        result, _ = self.exchange(["\n", "FAIL\n"])
        self.assertNotEqual(0, result.returncode)

    def test_empty_readback_is_a_failure(self):
        result, _ = self.exchange(["\n", "OK\n", "\n"])
        self.assertNotEqual(0, result.returncode)

    def test_zero_length_readback_is_a_failure(self):
        result, _ = self.exchange(["", "OK\n", ""])
        self.assertNotEqual(0, result.returncode)

    def test_wrong_readback_is_a_failure(self):
        result, _ = self.exchange(["\n", "OK\n", "000600101c440032\n"])
        self.assertNotEqual(0, result.returncode)

    def test_unsupported_get_still_allows_idempotent_injection(self):
        result, _ = self.exchange(["UNKNOWN COMMAND\n", "OK\n", "UNKNOWN COMMAND\n"])
        self.assertEqual(0, result.returncode, result.stderr)

    def test_blocked_replies_still_allow_injection(self):
        result, commands = self.exchange([None, None, None])
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("WFD_SUBELEM_SET 0 " + self.HEX, commands)


if __name__ == "__main__":
    unittest.main()
