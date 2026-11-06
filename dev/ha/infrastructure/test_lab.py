import unittest
from unittest.mock import patch
from lab import Lab


class FenceGuardTest(unittest.TestCase):
    def test_foreign_container_is_never_removed(self):
        lab = Lab('guard')
        lab.names = ['foreign']
        with patch('lab.command', return_value='[{"Config":{"Labels":{"titan.ha.lab":"another-run"}}}]') as command:
            with self.assertRaises(ValueError):
                lab.fence('foreign')
            self.assertEqual(command.call_count, 1)

    def test_failed_removal_prevents_success(self):
        lab = Lab('guard')
        lab.names = ['own']
        info = '[{"Config":{"Labels":{"titan.ha.lab":"' + lab.id + '"}}}]'
        with patch('lab.command', side_effect=[info, RuntimeError('stop failed')]):
            with self.assertRaisesRegex(RuntimeError, 'stop failed'):
                lab.fence('own')
        self.assertEqual(lab.names, ['own'])

    def test_remaining_old_node_is_not_accepted_as_fenced(self):
        lab = Lab('guard')
        lab.names = ['own']
        info = '[{"Config":{"Labels":{"titan.ha.lab":"' + lab.id + '"}}}]'
        with patch('lab.command', side_effect=[info, '', 'still-present']):
            with self.assertRaisesRegex(RuntimeError, '차단'):
                lab.fence('own')


if __name__ == '__main__':
    unittest.main()
