# Progress yet to make

1. Extend correlated Agent#ask with cancellation propagation and richer remote failure details.
2. Provide a match syntax for a behavior using its full URN path that can match an agent's or an agent handle's
   behavior, considering also any inherited traits or behaviors.
3. A behavior's inheritance list is now made of Import objects that can carry a local name to enable using a `super`-like syntax on overridden methods. This should be supported by the compiler.
4. Provide Java @Actor definitions that apply to a known Java type (e.g. Number or String) so that a literal may receive
   messages and gets compiled into a call to the (static) verb. So `"string".substring(x)` becomes possible as long as
   the string is in a variable. These can also work with casts.

## Worldview baseline review

- [ ] **Check realm compatibility against working observation queries.** Start with
  the [Freshwater and Elevation case](DISTRIBUTED_QUALITY_RESOLUTION.md#checks-against-imod).
  Retain Elevation's terrestrial requirement. Trace the effective bearer through
  `describes` and `applies to`, including inherited identity requirements. Compare
  rivers, lakes, wetlands, marine waters and land. Decide whether inland geography
  and aquatic habitat need independent classifications. Check disjointness and
  satisfiability before choosing a taxonomic parent or a same-bearer consequence.
  Record expected declaration, classification and resolution outcomes for each case.
- [ ] **Check singular and collective bearer proofs together.** Explain why
  Elevation on a Terrestrial Region and its `of each` form differ. Compare the
  same pair for CatchmentArea. Separate missing worldview declarations from lost
  collective or identity information in Services. Include positive and negative
  examples using the accepted worldview and its pinned ODO release.
- [ ] **Articulate catchment quantities and upper contexts.** Identify how the
  baseline represents a watershed, its outlet and a country. Distinguish locally
  generated baseflow volume, outlet volume and discharge, with native bearer,
  units and interval for each. Specify which observations can support a country
  result for crossing and nested catchments, including a case where no unique
  allocation is possible.

# Progress made

* Casts are now implemented syntactically for all statements with value semantics, as well as functional message calls and other functional expressions in parameter lists. 

* There is now syntactic support for the new statements `switch` and `yield` (the latter should only be used, java-like, within `switch` to serve as the functional return value of the switch). 

* Casts with 'as' are admitted in return, yield, fire, for, do, while and if, as well as after a parameter of a call, an expression or an identifier. No semantic support or translation is yet available. Switch is also used in all statement/calls that admit a value.
