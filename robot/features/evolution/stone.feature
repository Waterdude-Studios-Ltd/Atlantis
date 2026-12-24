@neoforge-pixelmon @evolution
Feature: Evolution with a stone

  A Pokémon in the world evolves when its owner uses the right stone on it. An addon hears of it one time.

  Scenario: A Pokémon evolves with a stone
    Given the player has an Eevee
    And the player has 2 Fire Stones
    When the player sends out Eevee
    And the player uses the Fire Stone on Eevee
    And the player watches the evolution to its end
    Then the party is one Flareon
    And the inventory has 1 Fire Stone
    And an addon was told "evolved into Flareon" once
