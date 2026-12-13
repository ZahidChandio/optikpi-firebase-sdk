import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:optikpi_push/optikpi_push.dart';

void main() {
  test('optikpiPushVersion matches pubspec.yaml and CHANGELOG.md', () {
    final pubspec = File('pubspec.yaml').readAsStringSync();
    final version = RegExp(r'^version:\s*(\S+)', multiLine: true).firstMatch(pubspec)!.group(1);
    expect(optikpiPushVersion, version);
    expect(File('CHANGELOG.md').readAsStringSync(), contains('## $version'));
  });
}
