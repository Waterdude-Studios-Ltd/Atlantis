@neoforge-pixelmon @held-items
Feature: Held items in the PC

  The PC has a mode for held items. A click on two Pokémon swaps their items, and a shift-click gives an item back to the
  player. An addon can refuse both. Then nothing moves and nothing is lost.

  Background:
    Given the player has a Pikachu that holds Leftovers
    And the player has an Eevee
    And the player has 4 Leftovers

  Scenario: Two Pokémon swap their items
    When the player opens the PC
    And the player switches the PC to held items
    And the player clicks Pikachu
    And the player clicks Eevee
    Then Pikachu holds nothing
    And Eevee holds Leftovers
    And the inventory has 4 Leftovers

  Scenario: An addon refuses the swap
    Given an addon refuses held items
    When the player opens the PC
    And the player switches the PC to held items
    And the player clicks Pikachu
    And the player clicks Eevee
    Then the chat says "Eevee may not hold Leftovers!"
    And Pikachu holds Leftovers
    And Eevee holds nothing
    And the inventory has 4 Leftovers

  Scenario: An addon refuses the swap with a Pokémon in a box
    Given the PC has a Snorlax
    And an addon refuses held items
    When the player opens the PC
    And the player switches the PC to held items
    And the player clicks Pikachu
    And the player clicks Snorlax
    Then the chat says "Snorlax may not hold Leftovers!"
    And Pikachu holds Leftovers
    And Snorlax holds nothing
    And the inventory has 4 Leftovers

  Scenario: An addon refuses the swap in creative mode
    Given an addon refuses held items
    And the player is in creative mode
    When the player opens the PC
    And the player switches the PC to held items
    And the player clicks Pikachu
    And the player clicks Eevee
    Then the chat says "Eevee may not hold Leftovers!"
    And Pikachu holds Leftovers
    And Eevee holds nothing
    And the inventory has 4 Leftovers

  Scenario: The player takes the item back
    When the player opens the PC
    And the player switches the PC to held items
    And the player shift-clicks Pikachu
    Then Pikachu holds nothing
    And the inventory has 5 Leftovers

  Scenario: An addon refuses to give the item back
    Given an addon refuses held items
    When the player opens the PC
    And the player switches the PC to held items
    And the player shift-clicks Pikachu
    Then the chat says "Pikachu must keep its item!"
    And Pikachu holds Leftovers
    And the inventory has 4 Leftovers
