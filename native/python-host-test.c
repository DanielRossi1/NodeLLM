#include "python-runtime.h"
#include <stdarg.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
int run_script_expectations(int count,char **paths);
static char output[16384];
static char frame[4096];
static void test(const char *source,int expected,const char *text) {
    size_t length=0;int status=nodellm_python_run(source,strlen(source),NULL,0,output,sizeof(output)-1,&length);output[length]=0;
    if (status!=expected || !strstr(output,text)) { fprintf(stderr,"Unexpected Python result %d: %s\n",status,output);exit(1); }
}
/* Appends one "<nameBytes> <sourceBytes>\n<name><source>" record to the frame; the first record is the entry path. */
static size_t record(size_t at,const char *name,const char *text) {
    at+=(size_t)snprintf(frame+at,sizeof(frame)-at,"%zu %zu\n%s%s",strlen(name),strlen(text),name,text);
    return at;
}
/* Runs [source] as the project file [entry] with the given modules (name, text pairs, ending with NULL). */
static void project(const char *entry,const char *source,int expected,const char *text,...) {
    size_t at=record(0,"",entry);
    va_list items;va_start(items,text);
    for (const char *name=va_arg(items,const char *);name;name=va_arg(items,const char *)) at=record(at,name,va_arg(items,const char *));
    va_end(items);
    size_t length=0;int status=nodellm_python_run(source,strlen(source),frame,at,output,sizeof(output)-1,&length);output[length]=0;
    if (status!=expected || !strstr(output,text)) { fprintf(stderr,"Unexpected project result %d for %s: %s\n",status,entry,output);exit(1); }
}
int main(int argc,char **argv) {
    test("print(6*7)\nprint('è 🚀')",0,"42\nè 🚀");
    test("print([i*i for i in range(4)])",0,"[0, 1, 4, 9]");
    test("import os",1,"ImportError");test("open('/etc/passwd')",1,"File access is not available");
    test("while True: pass",1,"time limit exceeded");
    test("try:\n while True: pass\nexcept BaseException:\n while True: pass",1,"time limit exceeded");
    test("a=bytearray(40*1024*1024)",1,"MemoryError");
    test("for i in range(10000): print('x'*100)",1,"Output");
    test("saved=237",0,"");test("print(saved)",1,"NameError");
    test("print(7319+1)",0,"7320");
    test("import pytest\nprint(pytest.approx(1)==1)",0,"True");
    test("from pytest import raises\nwith raises(ZeroDivisionError):\n 1/0\nprint('caught')",0,"caught\n");
    test("import unittest\nprint(unittest.TestCase.__name__)",0,"TestCase\n");
    test("print('a')\nraise SystemExit(1)",1,"a\n");
    test("import time",1,"ImportError");test("import socket",1,"ImportError");test("import sys",1,"ImportError");
    test("def f():\n raise ValueError('boom')\nf()",1,"ValueError: boom");
    test("import re\nre.match('(a+)+$', 'a'*28+'!')",1,"time limit exceeded");
    project("tests/test_somma.py","import utils\nprint(utils.somma(2,3))",0,"5\n","utils.py","def somma(a,b):\n    return a+b\n",NULL);
    project("tests/test_x.py","import helper\nprint(helper.V)",0,"4\n","tests/helper.py","V=4\n",NULL);
    project("main.py","import pkg.sub\nfrom pkg.sub import Y\nimport pkg\nprint(pkg.X, pkg.sub.Y, Y)",0,"7 8 8\n","pkg/__init__.py","X=7\n","pkg/sub.py","Y=8\n",NULL);
    project("main.py","import once\nimport once\nprint('done')",0,"loaded\ndone\n","once.py","print('loaded')\n",NULL);
    project("main.py","import a\nprint(a.B)",0,"2\n","a.py","import b\nB=b.C+1\n","b.py","C=1\n",NULL);
    project("main.py","import math\nimport helper\nprint(math.pi>3, helper.V)",0,"True 1\n","helper.py","V=1\n",NULL);
    project("main.py","import nothere\n",1,"ImportError",NULL);
    project("tests/test_somma.py","import utils\nimport pytest\nprint(utils.somma(2,3))\ndef test_somma():\n    assert utils.somma(2,3)==5\n",0,"5\nPASSED test_somma\n1 passed, 0 failed\n","utils.py","def somma(a,b):\n    return a+b\n",NULL);
    /* pytest-style test files: test_* and *_test.py entries run every test_ function after the module. */
    project("tests/test_math.py","def test_add():\n    assert 1+1==2\ndef test_ok():\n    pass\n",0,"PASSED test_add\nPASSED test_ok\n2 passed, 0 failed\n",NULL);
    project("tests/test_bad.py","def test_good():\n    pass\ndef test_bad():\n    assert 1==2,'nope'\n",1,"FAILED test_bad (tests/test_bad.py:4): assert 1==2,'nope' -> AssertionError: nope (left: 1, right: 2)\nPASSED test_good\n1 passed, 1 failed\n",NULL);
    project("tests/test_plain.py","def test_plain():\n    assert False\n",1,"FAILED test_plain (tests/test_plain.py:2): assert False -> AssertionError\n0 passed, 1 failed\n",NULL);
    project("calc_test.py","def test_z():\n    assert True\n",0,"PASSED test_z\n1 passed, 0 failed\n",NULL);
    project("tests/test_empty.py","x=1\n",0,"no test_ functions found\n0 passed, 0 failed\n",NULL);
    project("tests/test_top.py","raise ValueError('top')\ndef test_a():\n    pass\n",1,"ValueError: top",NULL);
    project("tests/test_manual.py","__test_mode__ = False\ndef test_never():\n    raise ValueError('never')\nprint('module ran')\n",0,"module ran\n",NULL);
    project("tests/test_shadow.py","import pytest\nprint(pytest.V)\ndef test_k():\n    pass\n",0,"4\nPASSED test_k\n1 passed, 0 failed\n","pytest.py","V=4\n",NULL);
    project("main.py","def test_x():\n    raise ValueError('x')\nprint('main')\n",0,"main\n",NULL);
    project("tests/helpers.py","def test_h():\n    raise ValueError('h')\nprint('helpers')\n",0,"helpers\n",NULL);
    project("test_notes.txt","def test_n():\n    raise ValueError('n')\nprint('notes')\n",0,"notes\n",NULL);
    /* pytest helpers: raises (type and match), approx, fail and skip; parametrize is refused with a clear message. */
    project("tests/test_raises.py","import pytest\ndef test_raises():\n    with pytest.raises(ValueError, match='bad'):\n        raise ValueError('bad input')\n",0,"PASSED test_raises\n1 passed, 0 failed\n",NULL);
    project("tests/test_missing.py","import pytest\ndef test_missing():\n    with pytest.raises(KeyError):\n        pass\n",1,"FAILED test_missing (tests/test_missing.py:",NULL);
    project("tests/test_match.py","import pytest\ndef test_match():\n    with pytest.raises(ValueError, match='bad'):\n        raise ValueError('other')\n",1,"FAILED test_match (tests/test_match.py:",NULL);
    project("tests/test_wrong.py","import pytest\ndef test_wrong():\n    with pytest.raises(KeyError):\n        raise ValueError('x')\n",1,"FAILED test_wrong (tests/test_wrong.py:",NULL);
    project("tests/test_approx.py","import pytest\ndef test_approx():\n    assert 0.1+0.2==pytest.approx(0.3)\n    assert 0.3!=pytest.approx(0.4)\n    assert [1.0,2.0]==pytest.approx([1.0,2.0+1e-13])\n    assert 1.0==pytest.approx(1.05,rel=0.1)\n",0,"PASSED test_approx\n",NULL);
    project("tests/test_approx_fail.py","import pytest\ndef test_approx_fail():\n    assert 1.0==pytest.approx(1.1)\n",1,"FAILED test_approx_fail (tests/test_approx_fail.py:3): assert 1.0==pytest.approx(1.1) -> AssertionError",NULL);
    project("tests/test_skip.py","import pytest\ndef test_skip():\n    pytest.skip('no network')\ndef test_fail():\n    pytest.fail('custom')\ndef test_pass():\n    pass\n",1,"FAILED test_fail (tests/test_skip.py:5): pytest.fail('custom') -> Failed: custom\nPASSED test_pass\nSKIPPED test_skip: no network\n1 passed, 1 failed, 1 skipped\n",NULL);
    /* A failing comparison names the entry line, its source and both values; a helper module failure names the call line in the entry. */
    project("tests/test_media.py","def media(xs):\n    return xs[0]\ndef test_media():\n    assert media([1, 2.5, 3]) == 2.5\n",1,"FAILED test_media (tests/test_media.py:4): assert media([1, 2.5, 3]) == 2.5 -> AssertionError (left: 1, right: 2.5)\n0 passed, 1 failed\n",NULL);
    project("tests/test_helper.py","import utils\ndef test_h():\n    utils.check(2)\n",1,"FAILED test_h (tests/test_helper.py:3): utils.check(2) -> AssertionError\n0 passed, 1 failed\n","utils.py","def check(x):\n    assert x==3\n",NULL);
    project("tests/test_locals.py","def test_loc():\n    x = 5\n    assert x==6\n",1,"FAILED test_loc (tests/test_locals.py:3): assert x==6 -> AssertionError\n",NULL);
    project("tests/test_param.py","import pytest\n@pytest.mark.parametrize('x',[1,2])\ndef test_p(x):\n    pass\n",1,"NotImplementedError: parametrize not supported",NULL);
    project("main.py","import pkg.sub\n",1,"ImportError: no module named 'pkg'","pkg/sub.py","Y=8\n",NULL);
    project("main.py","import bad\n",1,"ValueError: boom","bad.py","raise ValueError('boom')\n",NULL);
    project("main.py","import sibling\n",1,"ImportError","other/sibling.py","V=1\n",NULL);
    project("main.py","import math\nprint(math.sqrt(9))",0,"3.0\n",NULL);
    /* An abort inside a project import leaves no stale jump callbacks for the next run (it used to hang on the next exception). */
    project("main.py","from helper import V\n",1,"time limit exceeded","helper.py","while True:\n    pass\n",NULL);
    project("main.py","from helper import V\n",1,"ValueError: x","helper.py","raise ValueError('x')\n",NULL);
    project("tests/test_after_abort.py","import unittest\ntry:\n    import broken\nexcept ValueError:\n    print('caught')\nclass TestAfter(unittest.TestCase):\n    def test_ok(self):\n        self.assertTrue(True)\n",0,"caught\nPASSED TestAfter.test_ok\n1 passed, 0 failed\n","broken.py","raise ValueError('bad')\n",NULL);
    /* unittest in the entry, in a project module loaded first, via `from unittest import`, at the root, and in another frame file. */
    project("tests/test_media.py","import unittest\nfrom matematica import media\nclass T(unittest.TestCase):\n    def test_m(self):\n        self.assertEqual(media([1, 2.5, 3]), 1)\n",0,"PASSED T.test_m\n1 passed, 0 failed\n","matematica.py","import unittest\ndef media(xs):\n    return xs[0]\n",NULL);
    project("tests/test_media.py","from unittest import TestCase\nfrom matematica import media\nclass T(TestCase):\n    def test_m(self):\n        self.assertEqual(media([1]), 1)\n",0,"PASSED T.test_m\n","matematica.py","def media(xs):\n    return xs[0]\n",NULL);
    project("test_root.py","import unittest\nclass T(unittest.TestCase):\n    def test_r(self):\n        pass\n",0,"PASSED T.test_r\n",NULL);
    project("tests/test_media.py","from matematica import media\ndef test_m():\n    assert media([1]) == 1\n",0,"PASSED test_m\n",
        "matematica.py","def media(xs):\n    return xs[0]\n","tests/test_other.py","import unittest\nclass T(unittest.TestCase):\n    def test_o(self):\n        pass\n",NULL);
    /* unittest-style tests: TestCase methods, setUp/tearDown, assertions, skip, raises and main(); same report as pytest. */
    project("tests/test_ok.py","import unittest\nclass TestMath(unittest.TestCase):\n    def setUp(self):\n        self.base = 10\n    def test_add(self):\n        self.assertEqual(self.base + 1, 11)\n    def test_true(self):\n        self.assertTrue(self.base > 0)\n",0,"PASSED TestMath.test_add\nPASSED TestMath.test_true\n2 passed, 0 failed\n",NULL);
    project("tests/test_bad.py","import unittest\nclass TestBad(unittest.TestCase):\n    def test_equal(self):\n        self.assertEqual(1, 2)\n    def test_ok(self):\n        pass\n",1,"FAILED TestBad.test_equal (tests/test_bad.py:4): self.assertEqual(1, 2) -> AssertionError: 1 != 2\nPASSED TestBad.test_ok\n1 passed, 1 failed\n",NULL);
    project("tests/test_float.py","import unittest\nclass TestFloat(unittest.TestCase):\n    def test_places(self):\n        self.assertAlmostEqual(0.1 + 0.2, 0.3)\n        self.assertAlmostEqual(1.0, 1.05, delta=0.1)\n    def test_far(self):\n        self.assertAlmostEqual(1.0, 1.1)\n",1,"FAILED TestFloat.test_far (tests/test_float.py:7): self.assertAlmostEqual(1.0, 1.1) -> AssertionError: 1.0 != 1.1 within 7 places\nPASSED TestFloat.test_places\n1 passed, 1 failed\n",NULL);
    project("tests/test_raise.py","import unittest\nclass TestRaise(unittest.TestCase):\n    def test_context(self):\n        with self.assertRaises(ValueError):\n            raise ValueError('bad')\n    def test_callable(self):\n        self.assertRaises(KeyError, {}.__getitem__, 'x')\n    def test_missing(self):\n        with self.assertRaises(KeyError):\n            pass\n",1,"PASSED TestRaise.test_callable\nPASSED TestRaise.test_context\nFAILED TestRaise.test_missing (tests/test_raise.py:10): pass -> AssertionError: KeyError not raised\n2 passed, 1 failed\n",NULL);
    project("tests/test_skip.py","import unittest\nclass TestSkip(unittest.TestCase):\n    @unittest.skip('no network')\n    def test_net(self):\n        self.fail('not reached')\n    def test_manual(self):\n        self.skipTest('manual')\n    def test_ok(self):\n        pass\n",0,"SKIPPED TestSkip.test_manual: manual\nSKIPPED TestSkip.test_net: no network\nPASSED TestSkip.test_ok\n1 passed, 0 failed, 2 skipped\n",NULL);
    project("tests/test_mixed.py","import unittest\nclass TestInside(unittest.TestCase):\n    def test_case(self):\n        self.assertTrue(True)\ndef test_function():\n    assert 1 + 1 == 2\n",0,"PASSED TestInside.test_case\nPASSED test_function\n2 passed, 0 failed\n",NULL);
    project("tests/test_inherit.py","import unittest\nclass Base(unittest.TestCase):\n    def test_shared(self):\n        self.assertEqual(self.value(), 3)\n    def value(self):\n        return 3\nclass Child(Base):\n    def value(self):\n        return 3\n",0,"PASSED Base.test_shared\nPASSED Child.test_shared\n2 passed, 0 failed\n",NULL);
    project("tests/test_once.py","import unittest\nRUNS = []\nclass TestOnce(unittest.TestCase):\n    def test_x(self):\n        RUNS.append(1)\n        self.assertEqual(len(RUNS), 1)\nunittest.main()\nprint('module ran')\n",0,"module ran\nPASSED TestOnce.test_x\n1 passed, 0 failed\n",NULL);
    project("main.py","import unittest\nclass TestMain(unittest.TestCase):\n    def test_one(self):\n        self.assertIn(2, [1, 2])\nunittest.main()\nprint('after')\n",0,"PASSED TestMain.test_one\n1 passed, 0 failed\nafter\n",NULL);
    project("main.py","import unittest\nclass TestMain(unittest.TestCase):\n    def test_two(self):\n        self.assertFalse(True)\nunittest.main()\nprint('never')\n",1,"FAILED TestMain.test_two (main.py:4): self.assertFalse(True) -> AssertionError: True is not false\n0 passed, 1 failed\n",NULL);
    puts("MicroPython host checks passed: arithmetic, Unicode, lists, no file/OS, uncatchable timeout, heap/output limits, clean subsequent VM");
    if (run_script_expectations(argc-1,argv+1)) return 1;
    return 0;
}
