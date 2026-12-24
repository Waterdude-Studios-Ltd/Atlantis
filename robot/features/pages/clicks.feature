@neoforge-pixelmon @pages
Feature: Clicks on a page

  A page of an addon looks like a chest, but its items are buttons. The Diamond buys one with a click, the Paper counts its
  clicks, and the Emerald wants a second click as a confirmation. No item leaves the page.

  Background:
    When the player opens the test page

  Scenario: A click buys one
    When the player clicks the Diamond
    Then the Diamond says "Bought: 1"

  Scenario: A double click buys only one
    When the player double-clicks the Diamond
    Then the Diamond says "Bought: 1"

  Scenario: Slow clicks count
    When the player clicks the Paper 5 times
    Then the Paper says "Clicks: 5"

  Scenario: Quick clicks count too
    When the player quickly clicks the Paper 10 times
    Then the Paper counted each click that the page took

  Scenario: A double click does not confirm
    When the player double-clicks the Emerald
    Then the Emerald says "Click again"
    And 3 seconds later the Emerald says "Confirmed: 0" again

  Scenario: Two clicks with a pause confirm
    When the player clicks the Emerald
    Then the Emerald says "Click again"
    When the player clicks the Emerald again a second later
    Then the Emerald says "Confirmed: 1"

  Scenario Outline: No item leaves the page after a shift-click on the <button>
    When the player shift-clicks the <button>
    Then the page got the shift-click on the <button>
    And the cursor holds nothing
    And the inventory is empty
    And each button is still in its place

    Examples:
      | button  |
      | Diamond |
      | Emerald |

  Scenario Outline: No item leaves the page after a number key on the <button>
    When the player presses 3 over the <button>
    Then the page got the number key on the <button>
    And the cursor holds nothing
    And the inventory is empty
    And each button is still in its place

    Examples:
      | button  |
      | Diamond |
      | Emerald |
