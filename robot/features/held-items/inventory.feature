@neoforge-pixelmon @held-items
Feature: Held items in the inventory

  The inventory shows the party, and each Pokémon has a slot for the item that it holds. An addon can refuse a held item.
  Then the player keeps every item, and sees this at once.

  Background:
    Given the player has a Pikachu
    And the player has 5 Leftovers

  Scenario: One item goes from the cursor to the Pokémon
    When the player opens the inventory
    And the player takes the Leftovers
    And the player clicks the held item slot of Pikachu
    Then Pikachu holds Leftovers
    And the cursor holds 4 Leftovers

  Scenario: An addon refuses the item
    Given an addon refuses held items
    When the player opens the inventory
    And the player takes the Leftovers
    And the player clicks the held item slot of Pikachu
    Then the chat says "Pikachu may not hold Leftovers!"
    And the cursor holds 5 Leftovers
    And Pikachu holds nothing
    When the player closes the inventory
    Then the inventory has 5 Leftovers
    And Pikachu holds nothing

  Scenario: An addon refuses the item in creative mode
    Given an addon refuses held items
    And the player is in creative mode
    When the player opens the inventory
    And the player takes the Leftovers
    And the player clicks the held item slot of Pikachu
    Then the chat says "Pikachu may not hold Leftovers!"
    And the cursor holds 5 Leftovers
    And Pikachu holds nothing

  Scenario: The item moves when the addon allows it again
    Given an addon refuses held items
    When the player opens the inventory
    And the player takes the Leftovers
    And the player clicks the held item slot of Pikachu
    Then Pikachu holds nothing
    When the addon allows held items again
    And the player clicks the held item slot of Pikachu
    Then Pikachu holds Leftovers
    And the cursor holds 4 Leftovers

  Scenario: The item moves in survival mode after a refusal in creative mode
    Given an addon refuses held items
    And the player is in creative mode
    When the player opens the inventory
    And the player takes the Leftovers
    And the player clicks the held item slot of Pikachu
    Then the chat says "Pikachu may not hold Leftovers!"
    When the player closes the inventory
    And the addon allows held items again
    And the player goes back to survival mode
    And the player has 5 Leftovers
    And the player opens the inventory
    And the player takes the Leftovers
    And the player clicks the held item slot of Pikachu
    Then Pikachu holds Leftovers
    And the cursor holds 4 Leftovers
