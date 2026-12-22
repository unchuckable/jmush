---
type: Reference
title: "Stacks, variables and structures"
description: "Per-object runtime state that is never saved: stacks, x-variables, structures and instances."
tags: [model, functions]
---

# Stacks, variables and structures

## Stacks and x-variables

**Stacks and x-variables** live on the object in a `model.TransientState`
(`MushObject.getTransientState()` creates it on first use, `findTransientState()` doesn't):
runtime-only state C keeps in `objstack_htab`/`vars_htab` -- it outlives commands but is never
saved, and is cleared per object only (no global clear exists in C). Its limit counters reproduce
C's `stack_count`/`vars_count` drift exactly (so `stack_limit` effectively bites only on a stack's
first item); variable keys are lowercased and cut to C's 63-character `<dbref>.<name>` sbuf
(`variableKey`), and the name order is a plain `HashMap`'s (C's is hash order -- unspecified either
way).

`VariableFunctions`: `push`/`pop`/`toss`/`popn` (C's separator-once quirk)/`peek` (reports arity as
`POP`)/`dup`/`swap`/`empty`/`items`/`lstack`, `setx`/`x`/`xvars`/`let` (`rawArgs`; only the first
name is lowercased before saving old values, as in C)/`lvars`/`clearvars`.

## Structures

**Structures** are `TransientState.structures()`, a `model.ObjectStructures`: C's four tables
(`structs_htab`/`cdefs_htab`/`instance_htab`/`instdata_htab`) per object, keyed by C's own strings
(`<structure>.<component>`, `<instance>.<component>`) with `hashadd`'s first-add-wins, so repeated
or dotted names collide as in C. `StructureFunctions`:
`structure`/`unstructure`/`construct`/`load`/`z`/`modify`/`unload`/`destruct`/`lstructures`/`linstances`
(C's notify-and-`0` failures, limits that refuse only past the count, untyped defaults, `modify`
lowercasing only for typed structures; an empty default list starts instances empty where C reads
uninitialized memory -- a listed divergence).

The oracle recorder clears God's and every world object's stack, variables, instances and structures
before each case.

See also: [Game objects and the database](objects.md).
