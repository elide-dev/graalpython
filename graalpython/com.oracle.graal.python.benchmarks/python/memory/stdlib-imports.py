# The interpreter after importing a fixed set of standard library modules. Run as a script by
# .github/elide/codspeed-bench, see benchmarks.txt; startup/stdlib-imports.py starts it as a process
# too, so both suites import the same set.
import argparse
import asyncio
import collections
import dataclasses
import datetime
import decimal
import json
import logging
import pathlib
import re
import subprocess
import typing
